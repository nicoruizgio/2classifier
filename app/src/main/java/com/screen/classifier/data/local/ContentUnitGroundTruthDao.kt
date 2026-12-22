package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ContentUnitGroundTruthDao {

    @Query(
        """
        SELECT * FROM content_unit_ground_truth
        WHERE session_id = :sessionId
        ORDER BY content_unit_id ASC
        """,
    )
    fun observeBySessionId(sessionId: Long): Flow<List<ContentUnitGroundTruthEntity>>

    @Query(
        """
        SELECT * FROM content_unit_ground_truth
        WHERE session_id = :sessionId
        ORDER BY content_unit_id ASC
        """,
    )
    suspend fun getBySessionId(sessionId: Long): List<ContentUnitGroundTruthEntity>

    @Query("SELECT * FROM content_unit_ground_truth ORDER BY content_unit_id ASC")
    suspend fun getAll(): List<ContentUnitGroundTruthEntity>

    @Query("SELECT * FROM content_unit_ground_truth WHERE content_unit_id = :contentUnitId LIMIT 1")
    suspend fun getByContentUnitId(contentUnitId: Long): ContentUnitGroundTruthEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ContentUnitGroundTruthEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ContentUnitGroundTruthEntity>)

    @Query("DELETE FROM content_unit_ground_truth WHERE content_unit_id = :contentUnitId")
    suspend fun deleteByContentUnitId(contentUnitId: Long)
}
