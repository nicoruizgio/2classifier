package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ContentUnitDao {

    @Insert
    suspend fun insert(unit: ContentUnitEntity): Long

    @Query(
        """
        UPDATE content_units
        SET text = :text,
            author_handle = :authorHandle,
            is_sponsored = :isSponsored
        WHERE id = :id
        """,
    )
    suspend fun updateTextAndMetadata(
        id: Long,
        text: String,
        authorHandle: String?,
        isSponsored: Boolean,
    )

    @Query(
        """
        SELECT * FROM content_units
        WHERE session_id = :sessionId
        ORDER BY captured_at_millis ASC, id ASC
        """,
    )
    suspend fun getBySessionId(sessionId: Long): List<ContentUnitEntity>

    @Query(
        """
        SELECT * FROM content_units
        ORDER BY session_id ASC, captured_at_millis ASC, id ASC
        """,
    )
    suspend fun getAll(): List<ContentUnitEntity>

    @Query(
        """
        SELECT * FROM content_units
        WHERE session_id = :sessionId
        ORDER BY captured_at_millis ASC, id ASC
        """,
    )
    fun observeBySessionId(sessionId: Long): Flow<List<ContentUnitEntity>>

    @Query("SELECT COUNT(*) FROM content_units WHERE session_id = :sessionId")
    suspend fun countBySessionId(sessionId: Long): Int

    @Query("DELETE FROM content_units WHERE session_id = :sessionId")
    suspend fun deleteBySessionId(sessionId: Long)
}
