package com.screen.classifier.data

import com.screen.classifier.data.local.SessionDao
import com.screen.classifier.data.local.SessionEntity
import com.screen.classifier.domain.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SessionRepository(
    private val sessionDao: SessionDao,
) {
    fun observeSessions(): Flow<List<Session>> =
        sessionDao.observeAllSessionsWithCounts().map { rows -> rows.map { it.toDomain() } }

    fun observeSession(sessionId: Long): Flow<Session?> =
        sessionDao.observeSessionWithCount(sessionId).map { it?.toDomain() }

    suspend fun getAllSessions(): List<Session> =
        sessionDao.getAllSessionsWithCounts().map { it.toDomain() }

    suspend fun getActiveSession(): Session? =
        sessionDao.getActiveSession()?.toDomain()

    suspend fun startSession(startedAtMillis: Long): Session {
        val id = sessionDao.insert(
            SessionEntity(
                startedAtMillis = startedAtMillis,
                endedAtMillis = null,
            ),
        )
        return Session(
            id = id,
            startedAtMillis = startedAtMillis,
            endedAtMillis = null,
            contentUnitCount = 0,
        )
    }

    suspend fun closeAllActiveSessions(endedAtMillis: Long) {
        sessionDao.closeAllActiveSessions(endedAtMillis)
    }

    suspend fun deleteSession(sessionId: Long) {
        sessionDao.deleteById(sessionId)
    }
}
