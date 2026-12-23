package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface EvaluationDatasetDao {

    @Insert
    suspend fun insertDataset(dataset: EvaluationDatasetEntity): Long

    @Insert
    suspend fun insertUnits(units: List<EvaluationUnitEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDatasetSessions(links: List<EvaluationDatasetSessionEntity>)

    @Query("DELETE FROM evaluation_dataset_sessions WHERE dataset_id = :datasetId")
    suspend fun deleteDatasetSessions(datasetId: Long)

    @Transaction
    suspend fun insertDatasetWithUnits(
        dataset: EvaluationDatasetEntity,
        unitsFactory: (datasetId: Long) -> List<EvaluationUnitEntity>,
    ): Long {
        val datasetId = insertDataset(dataset)
        insertUnits(unitsFactory(datasetId))
        return datasetId
    }

    @Transaction
    suspend fun insertSessionDatasetWithLinks(
        dataset: EvaluationDatasetEntity,
        linksFactory: (datasetId: Long) -> List<EvaluationDatasetSessionEntity>,
    ): Long {
        val datasetId = insertDataset(dataset)
        val links = linksFactory(datasetId)
        if (links.isNotEmpty()) {
            insertDatasetSessions(links)
        }
        return datasetId
    }

    @Transaction
    suspend fun replaceDatasetSessions(
        datasetId: Long,
        links: List<EvaluationDatasetSessionEntity>,
    ) {
        deleteDatasetSessions(datasetId)
        if (links.isNotEmpty()) {
            insertDatasetSessions(links)
        }
        deleteOrphanedContentUnitScoresForDataset(datasetId)
        deleteOrphanedContentUnitLlmPredictionsForDataset(datasetId)
    }

    @Query(
        """
        SELECT d.*,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_units cu
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id)
               END AS unit_count,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_unit_ground_truth gt
                        INNER JOIN content_units cu ON cu.id = gt.content_unit_id
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id AND u.is_labeled = 1)
               END AS labeled_unit_count,
               (SELECT COUNT(*) FROM evaluation_dataset_sessions eds WHERE eds.dataset_id = d.id) AS session_count,
               (EXISTS (SELECT 1 FROM evaluation_scores s WHERE s.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_scores cs WHERE cs.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_llm_predictions p WHERE p.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_llm_predictions cp WHERE cp.dataset_id = d.id)
               ) AS has_results
        FROM evaluation_datasets d
        ORDER BY d.imported_at_millis DESC, d.id DESC
        """,
    )
    fun observeDatasetsWithUnitCount(): Flow<List<EvaluationDatasetWithUnitCount>>

    @Query(
        """
        SELECT d.*,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_units cu
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id)
               END AS unit_count,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_unit_ground_truth gt
                        INNER JOIN content_units cu ON cu.id = gt.content_unit_id
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id AND u.is_labeled = 1)
               END AS labeled_unit_count,
               (SELECT COUNT(*) FROM evaluation_dataset_sessions eds WHERE eds.dataset_id = d.id) AS session_count,
               (EXISTS (SELECT 1 FROM evaluation_scores s WHERE s.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_scores cs WHERE cs.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_llm_predictions p WHERE p.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_llm_predictions cp WHERE cp.dataset_id = d.id)
               ) AS has_results
        FROM evaluation_datasets d
        WHERE d.id = :datasetId
        LIMIT 1
        """,
    )
    suspend fun getDatasetWithUnitCount(datasetId: Long): EvaluationDatasetWithUnitCount?

    @Query(
        """
        SELECT d.*,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_units cu
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id)
               END AS unit_count,
               CASE
                   WHEN d.source_type = 'SESSIONS' THEN
                       (SELECT COUNT(*) FROM content_unit_ground_truth gt
                        INNER JOIN content_units cu ON cu.id = gt.content_unit_id
                        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
                        WHERE eds.dataset_id = d.id)
                   ELSE
                       (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id AND u.is_labeled = 1)
               END AS labeled_unit_count,
               (SELECT COUNT(*) FROM evaluation_dataset_sessions eds WHERE eds.dataset_id = d.id) AS session_count,
               (EXISTS (SELECT 1 FROM evaluation_scores s WHERE s.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_scores cs WHERE cs.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_llm_predictions p WHERE p.dataset_id = d.id)
                OR EXISTS (SELECT 1 FROM evaluation_content_unit_llm_predictions cp WHERE cp.dataset_id = d.id)
               ) AS has_results
        FROM evaluation_datasets d
        WHERE d.id = :datasetId
        LIMIT 1
        """,
    )
    fun observeDatasetWithUnitCount(datasetId: Long): Flow<EvaluationDatasetWithUnitCount?>

    @Query(
        """
        SELECT session_id FROM evaluation_dataset_sessions
        WHERE dataset_id = :datasetId
        ORDER BY session_id ASC
        """,
    )
    fun observeSessionIdsForDataset(datasetId: Long): Flow<List<Long>>

    @Query(
        """
        SELECT session_id FROM evaluation_dataset_sessions
        WHERE dataset_id = :datasetId
        ORDER BY session_id ASC
        """,
    )
    suspend fun getSessionIdsForDataset(datasetId: Long): List<Long>

    @Query(
        """
        SELECT * FROM evaluation_units
        WHERE dataset_id = :datasetId
        ORDER BY row_index ASC, id ASC
        """,
    )
    suspend fun getUnitsForDataset(datasetId: Long): List<EvaluationUnitEntity>

    @Query(
        """
        SELECT * FROM evaluation_units
        WHERE dataset_id = :datasetId
        ORDER BY row_index ASC, id ASC
        """,
    )
    fun observeUnitsForDataset(datasetId: Long): Flow<List<EvaluationUnitEntity>>

    @Query("SELECT * FROM evaluation_units WHERE id = :unitId LIMIT 1")
    suspend fun getEvaluationUnitById(unitId: Long): EvaluationUnitEntity?

    @Query(
        """
        UPDATE evaluation_units
        SET ground_truth_labels = :groundTruthLabels,
            is_labeled = :isLabeled
        WHERE id = :unitId
        """,
    )
    suspend fun updateEvaluationUnitGroundTruth(
        unitId: Long,
        groundTruthLabels: String,
        isLabeled: Boolean,
    )

    @Query(
        """
        UPDATE evaluation_datasets
        SET candidate_labels = :candidateLabels
        WHERE id = :datasetId
        """,
    )
    suspend fun updateCandidateLabels(
        datasetId: Long,
        candidateLabels: String,
    )

    @Query(
        """
        SELECT cu.* FROM content_units cu
        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
        WHERE eds.dataset_id = :datasetId
        ORDER BY cu.session_id ASC, cu.captured_at_millis ASC, cu.id ASC
        """,
    )
    fun observeSessionContentUnitsForDataset(datasetId: Long): Flow<List<ContentUnitEntity>>

    @Query(
        """
        SELECT cu.* FROM content_units cu
        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
        WHERE eds.dataset_id = :datasetId
        ORDER BY cu.session_id ASC, cu.captured_at_millis ASC, cu.id ASC
        """,
    )
    suspend fun getSessionContentUnitsForDataset(datasetId: Long): List<ContentUnitEntity>

    @Query(
        """
        SELECT gt.* FROM content_unit_ground_truth gt
        INNER JOIN content_units cu ON cu.id = gt.content_unit_id
        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
        WHERE eds.dataset_id = :datasetId
        ORDER BY gt.content_unit_id ASC
        """,
    )
    fun observeSessionGroundTruthForDataset(datasetId: Long): Flow<List<ContentUnitGroundTruthEntity>>

    @Query(
        """
        SELECT gt.* FROM content_unit_ground_truth gt
        INNER JOIN content_units cu ON cu.id = gt.content_unit_id
        INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
        WHERE eds.dataset_id = :datasetId
        ORDER BY gt.content_unit_id ASC
        """,
    )
    suspend fun getSessionGroundTruthForDataset(datasetId: Long): List<ContentUnitGroundTruthEntity>

    // --- Evaluation Runs ---

    @Insert
    suspend fun insertRun(run: EvaluationRunEntity): Long

    @Query(
        """
        SELECT * FROM evaluation_runs
        WHERE dataset_id = :datasetId
        ORDER BY created_at_millis DESC, id DESC
        """,
    )
    fun observeRunsForDataset(datasetId: Long): Flow<List<EvaluationRunEntity>>

    @Query(
        """
        SELECT * FROM evaluation_runs
        WHERE dataset_id = :datasetId
        ORDER BY created_at_millis DESC, id DESC
        """,
    )
    suspend fun getRunsForDataset(datasetId: Long): List<EvaluationRunEntity>

    @Query("SELECT * FROM evaluation_runs WHERE id = :runId LIMIT 1")
    fun observeRunById(runId: Long): Flow<EvaluationRunEntity?>

    @Query("SELECT * FROM evaluation_runs WHERE id = :runId LIMIT 1")
    suspend fun getRunById(runId: Long): EvaluationRunEntity?

    @Query(
        """
        SELECT * FROM evaluation_runs
        WHERE dataset_id = :datasetId
        ORDER BY created_at_millis DESC, id DESC
        LIMIT 1
        """,
    )
    suspend fun getLatestRunForDataset(datasetId: Long): EvaluationRunEntity?

    @Query(
        """
        SELECT * FROM evaluation_runs
        WHERE dataset_id = :datasetId
        ORDER BY created_at_millis DESC, id DESC
        LIMIT 1
        """,
    )
    fun observeLatestRunForDataset(datasetId: Long): Flow<EvaluationRunEntity?>

    @Query(
        """
        SELECT * FROM evaluation_runs
        WHERE dataset_id = :datasetId AND backend_type = 'ONNX'
        ORDER BY created_at_millis DESC, id DESC
        LIMIT 1
        """,
    )
    suspend fun getLatestOnnxRunForDataset(datasetId: Long): EvaluationRunEntity?

    @Query(
        """
        UPDATE evaluation_runs
        SET status = :status,
            processed_units = :processedUnits,
            completed_at_millis = :completedAtMillis,
            last_error = :lastError
        WHERE id = :runId
        """,
    )
    suspend fun updateRunState(
        runId: Long,
        status: String,
        processedUnits: Int,
        completedAtMillis: Long?,
        lastError: String?,
    )

    @Query(
        """
        UPDATE evaluation_runs
        SET status = 'CANCELLED', completed_at_millis = NULL, last_error = NULL
        WHERE dataset_id = :datasetId AND status IN ('QUEUED', 'RUNNING')
        """,
    )
    suspend fun cancelRunsInProgress(datasetId: Long)

    @Query(
        """
        UPDATE evaluation_datasets
        SET classification_status = 'QUEUED', classified_unit_count = 0, last_error = NULL
        WHERE id = :datasetId
        """,
    )
    suspend fun queueDataset(datasetId: Long)

    @Transaction
    suspend fun cancelRunsInProgressAndQueueDataset(datasetId: Long) {
        cancelRunsInProgress(datasetId)
        queueDataset(datasetId)
    }

    @Query(
        """
        UPDATE evaluation_datasets
        SET classification_status = 'QUEUED', classified_unit_count = 0, last_error = NULL
        WHERE id = :datasetId AND classification_status = 'RUNNING'
        """,
    )
    suspend fun requeueRunningDataset(datasetId: Long)

    @Transaction
    suspend fun cancelRunsInProgressAndRequeueRunningDataset(datasetId: Long) {
        cancelRunsInProgress(datasetId)
        requeueRunningDataset(datasetId)
    }

    @Query(
        """
        UPDATE evaluation_runs
        SET processed_units = :processedUnits
        WHERE id = :runId
        """,
    )
    suspend fun updateRunProcessedUnits(
        runId: Long,
        processedUnits: Int,
    )

    @Query("DELETE FROM evaluation_runs WHERE id = :runId")
    suspend fun deleteRunById(runId: Long)

    // --- ONNX Scores (run-scoped & latest-ONNX-run dataset compatibility) ---

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE run_id = :runId
        ORDER BY unit_id ASC, label ASC
        """,
    )
    suspend fun getScoresForRun(runId: Long): List<EvaluationScoreEntity>

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE run_id = :runId
        ORDER BY unit_id ASC, label ASC
        """,
    )
    fun observeScoresForRun(runId: Long): Flow<List<EvaluationScoreEntity>>

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE run_id = (
            SELECT id FROM evaluation_runs
            WHERE dataset_id = :datasetId AND backend_type = 'ONNX'
            ORDER BY created_at_millis DESC, id DESC
            LIMIT 1
        )
        ORDER BY unit_id ASC, label ASC
        """,
    )
    suspend fun getScoresForDataset(datasetId: Long): List<EvaluationScoreEntity>

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE run_id = (
            SELECT id FROM evaluation_runs
            WHERE dataset_id = :datasetId AND backend_type = 'ONNX'
            ORDER BY created_at_millis DESC, id DESC
            LIMIT 1
        )
        ORDER BY unit_id ASC, label ASC
        """,
    )
    fun observeScoresForDataset(datasetId: Long): Flow<List<EvaluationScoreEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScores(scores: List<EvaluationScoreEntity>)

    @Query("DELETE FROM evaluation_scores WHERE dataset_id = :datasetId")
    suspend fun deleteScoresForDataset(datasetId: Long)

    @Query(
        """
        SELECT * FROM evaluation_content_unit_scores
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    suspend fun getContentUnitScoresForRun(runId: Long): List<EvaluationContentUnitScoreEntity>

    @Query(
        """
        SELECT * FROM evaluation_content_unit_scores
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    fun observeContentUnitScoresForRun(runId: Long): Flow<List<EvaluationContentUnitScoreEntity>>

    @Query(
        """
        SELECT * FROM evaluation_content_unit_scores
        WHERE run_id = (
            SELECT id FROM evaluation_runs
            WHERE dataset_id = :datasetId AND backend_type = 'ONNX'
            ORDER BY created_at_millis DESC, id DESC
            LIMIT 1
        )
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    suspend fun getContentUnitScoresForDataset(datasetId: Long): List<EvaluationContentUnitScoreEntity>

    @Query(
        """
        SELECT * FROM evaluation_content_unit_scores
        WHERE run_id = (
            SELECT id FROM evaluation_runs
            WHERE dataset_id = :datasetId AND backend_type = 'ONNX'
            ORDER BY created_at_millis DESC, id DESC
            LIMIT 1
        )
        ORDER BY content_unit_id ASC, label ASC
        """,
    )
    fun observeContentUnitScoresForDataset(datasetId: Long): Flow<List<EvaluationContentUnitScoreEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContentUnitScores(scores: List<EvaluationContentUnitScoreEntity>)

    @Query("DELETE FROM evaluation_content_unit_scores WHERE dataset_id = :datasetId")
    suspend fun deleteContentUnitScoresForDataset(datasetId: Long)

    @Query(
        """
        DELETE FROM evaluation_content_unit_scores
        WHERE dataset_id = :datasetId
          AND content_unit_id NOT IN (
              SELECT cu.id FROM content_units cu
              INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
              WHERE eds.dataset_id = :datasetId
          )
        """,
    )
    suspend fun deleteOrphanedContentUnitScoresForDataset(datasetId: Long)

    // --- Discrete LLM Predictions (run-scoped) ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLlmPrediction(prediction: EvaluationLlmPredictionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLlmPredictions(predictions: List<EvaluationLlmPredictionEntity>)

    @Query(
        """
        SELECT * FROM evaluation_llm_predictions
        WHERE run_id = :runId
        ORDER BY unit_id ASC
        """,
    )
    suspend fun getLlmPredictionsForRun(runId: Long): List<EvaluationLlmPredictionEntity>

    @Query(
        """
        SELECT * FROM evaluation_llm_predictions
        WHERE run_id = :runId
        ORDER BY unit_id ASC
        """,
    )
    fun observeLlmPredictionsForRun(runId: Long): Flow<List<EvaluationLlmPredictionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContentUnitLlmPrediction(prediction: EvaluationContentUnitLlmPredictionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContentUnitLlmPredictions(predictions: List<EvaluationContentUnitLlmPredictionEntity>)

    @Query(
        """
        SELECT * FROM evaluation_content_unit_llm_predictions
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC
        """,
    )
    suspend fun getContentUnitLlmPredictionsForRun(runId: Long): List<EvaluationContentUnitLlmPredictionEntity>

    @Query(
        """
        SELECT * FROM evaluation_content_unit_llm_predictions
        WHERE run_id = :runId
        ORDER BY content_unit_id ASC
        """,
    )
    fun observeContentUnitLlmPredictionsForRun(runId: Long): Flow<List<EvaluationContentUnitLlmPredictionEntity>>

    @Query(
        """
        DELETE FROM evaluation_content_unit_llm_predictions
        WHERE dataset_id = :datasetId
          AND content_unit_id NOT IN (
              SELECT cu.id FROM content_units cu
              INNER JOIN evaluation_dataset_sessions eds ON eds.session_id = cu.session_id
              WHERE eds.dataset_id = :datasetId
          )
        """,
    )
    suspend fun deleteOrphanedContentUnitLlmPredictionsForDataset(datasetId: Long)

    @Query(
        """
        UPDATE evaluation_datasets
        SET classification_status = :status,
            classified_unit_count = :classifiedUnitCount,
            classified_at_millis = :classifiedAtMillis,
            last_error = :lastError
        WHERE id = :datasetId
        """,
    )
    suspend fun updateClassificationState(
        datasetId: Long,
        status: String,
        classifiedUnitCount: Int,
        classifiedAtMillis: Long?,
        lastError: String?,
    )

    @Query(
        """
        UPDATE evaluation_datasets
        SET classified_unit_count = :classifiedUnitCount
        WHERE id = :datasetId
        """,
    )
    suspend fun updateClassifiedUnitCount(
        datasetId: Long,
        classifiedUnitCount: Int,
    )

    @Query("DELETE FROM evaluation_datasets WHERE id = :datasetId")
    suspend fun deleteDatasetById(datasetId: Long)
}
