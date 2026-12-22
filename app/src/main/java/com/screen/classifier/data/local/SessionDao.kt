package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.screen.classifier.domain.Session
import kotlinx.coroutines.flow.Flow

data class SessionWithCount(
    val id: Long,
    @ColumnInfo(name = "started_at_millis")
    val startedAtMillis: Long,
    @ColumnInfo(name = "ended_at_millis")
    val endedAtMillis: Long?,
    @ColumnInfo(name = "content_unit_count")
    val contentUnitCount: Int,
) {
    fun toDomain(): Session = Session(
        id = id,
        startedAtMillis = startedAtMillis,
        endedAtMillis = endedAtMillis,
        contentUnitCount = contentUnitCount,
    )
}

@Dao
interface SessionDao {

    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("SELECT * FROM sessions WHERE ended_at_millis IS NULL ORDER BY started_at_millis DESC, id DESC LIMIT 1")
    suspend fun getActiveSession(): SessionEntity?

    @Query("UPDATE sessions SET ended_at_millis = :endedAtMillis WHERE id = :sessionId AND ended_at_millis IS NULL")
    suspend fun closeSession(sessionId: Long, endedAtMillis: Long)

    @Query("UPDATE sessions SET ended_at_millis = :endedAtMillis WHERE ended_at_millis IS NULL")
    suspend fun closeAllActiveSessions(endedAtMillis: Long)

    @Query("SELECT * FROM sessions ORDER BY started_at_millis DESC, id DESC")
    fun observeAllSessions(): Flow<List<SessionEntity>>

    @Query(
        """
        SELECT s.id,
               s.started_at_millis,
               s.ended_at_millis,
               COUNT(c.id) AS content_unit_count
        FROM sessions s
        LEFT JOIN content_units c ON c.session_id = s.id
        GROUP BY s.id
        ORDER BY s.started_at_millis DESC, s.id DESC
        """,
    )
    fun observeAllSessionsWithCounts(): Flow<List<SessionWithCount>>

    @Query(
        """
        SELECT s.id,
               s.started_at_millis,
               s.ended_at_millis,
               COUNT(c.id) AS content_unit_count
        FROM sessions s
        LEFT JOIN content_units c ON c.session_id = s.id
        WHERE s.id = :sessionId
        GROUP BY s.id
        """,
    )
    fun observeSessionWithCount(sessionId: Long): Flow<SessionWithCount?>

    @Query("SELECT * FROM sessions ORDER BY started_at_millis DESC, id DESC")
    suspend fun getAllSessions(): List<SessionEntity>

    @Query(
        """
        SELECT s.id,
               s.started_at_millis,
               s.ended_at_millis,
               COUNT(c.id) AS content_unit_count
        FROM sessions s
        LEFT JOIN content_units c ON c.session_id = s.id
        GROUP BY s.id
        ORDER BY s.started_at_millis DESC, s.id DESC
        """,
    )
    suspend fun getAllSessionsWithCounts(): List<SessionWithCount>

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    suspend fun deleteById(sessionId: Long)
}
