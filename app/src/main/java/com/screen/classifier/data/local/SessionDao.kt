package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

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

    @Query("SELECT * FROM sessions ORDER BY started_at_millis DESC, id DESC")
    suspend fun getAllSessions(): List<SessionEntity>

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    suspend fun deleteById(sessionId: Long)
}
