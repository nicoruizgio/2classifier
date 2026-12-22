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

    @Transaction
    suspend fun insertDatasetWithUnits(
        dataset: EvaluationDatasetEntity,
        unitsFactory: (datasetId: Long) -> List<EvaluationUnitEntity>,
    ): Long {
        val datasetId = insertDataset(dataset)
        insertUnits(unitsFactory(datasetId))
        return datasetId
    }

    @Query(
        """
        SELECT d.*,
               (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id) AS unit_count
        FROM evaluation_datasets d
        ORDER BY d.imported_at_millis DESC, d.id DESC
        """,
    )
    fun observeDatasetsWithUnitCount(): Flow<List<EvaluationDatasetWithUnitCount>>

    @Query(
        """
        SELECT d.*,
               (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id) AS unit_count
        FROM evaluation_datasets d
        WHERE d.id = :datasetId
        LIMIT 1
        """,
    )
    suspend fun getDatasetWithUnitCount(datasetId: Long): EvaluationDatasetWithUnitCount?

    @Query(
        """
        SELECT d.*,
               (SELECT COUNT(*) FROM evaluation_units u WHERE u.dataset_id = d.id) AS unit_count
        FROM evaluation_datasets d
        WHERE d.id = :datasetId
        LIMIT 1
        """,
    )
    fun observeDatasetWithUnitCount(datasetId: Long): Flow<EvaluationDatasetWithUnitCount?>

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

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE dataset_id = :datasetId
        ORDER BY unit_id ASC, label ASC
        """,
    )
    suspend fun getScoresForDataset(datasetId: Long): List<EvaluationScoreEntity>

    @Query(
        """
        SELECT * FROM evaluation_scores
        WHERE dataset_id = :datasetId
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
