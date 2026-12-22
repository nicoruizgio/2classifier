package com.screen.classifier.session

import com.screen.classifier.accessibility.AccessibilityTreeSnapshot
import com.screen.classifier.accessibility.InstagramContentParser
import com.screen.classifier.accessibility.PackageFilter
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates strict Instagram foreground/background Session boundaries with zero grace period,
 * and routes Instagram accessibility snapshots into Content Unit persistence.
 */
class SessionCoordinator(
    private val sessionRepository: SessionRepository,
    private val clock: Clock = SystemClock,
    private val contentUnitRepository: ContentUnitRepository? = null,
) {
    private val mutex = Mutex()

    /**
     * Handles a foreground window-state transition for [packageName].
     *
     * - When Instagram enters the foreground, starts a new Session if none is active.
     * - When any other package enters the foreground, immediately closes any active Session.
     * - Null/blank package names are ignored.
     */
    suspend fun onWindowStateChanged(packageName: CharSequence?) {
        val normalized = PackageFilter.normalizePackageName(packageName) ?: return
        mutex.withLock {
            if (PackageFilter.isInstagramPackage(normalized)) {
                if (sessionRepository.getActiveSession() == null) {
                    sessionRepository.startSession(startedAtMillis = clock.nowMillis())
                }
            } else {
                if (sessionRepository.getActiveSession() != null) {
                    sessionRepository.closeAllActiveSessions(endedAtMillis = clock.nowMillis())
                }
            }
        }
    }

    /**
     * Parses an Instagram [AccessibilityTreeSnapshot] and persists any extracted Content Units
     * into the active Session (starting a Session if Instagram is already in the foreground).
     *
     * Returns the number of inserted or updated Content Units.
     */
    suspend fun onInstagramSnapshot(snapshot: AccessibilityTreeSnapshot): Int {
        if (!PackageFilter.shouldInspectNodeHierarchy(snapshot.packageName)) {
            return 0
        }
        val repo = contentUnitRepository ?: return 0
        val parsedUnits = InstagramContentParser.parse(snapshot)
        if (parsedUnits.isEmpty()) return 0

        return mutex.withLock {
            val active = sessionRepository.getActiveSession()
                ?: sessionRepository.startSession(startedAtMillis = clock.nowMillis())
            repo.recordContentUnits(
                sessionId = active.id,
                units = parsedUnits,
                capturedAtMillis = snapshot.capturedAtMillis,
            )
        }
    }

    /**
     * Immediately ends any active Session when the screen turns off.
     */
    suspend fun onScreenOff() {
        closeActiveSession()
    }

    /**
     * Immediately ends any active Session when the Accessibility Service is interrupted or destroyed.
     */
    suspend fun onServiceDisconnected() {
        closeActiveSession()
    }

    suspend fun activeSession(): Session? = mutex.withLock {
        sessionRepository.getActiveSession()
    }

    private suspend fun closeActiveSession() {
        mutex.withLock {
            if (sessionRepository.getActiveSession() != null) {
                sessionRepository.closeAllActiveSessions(endedAtMillis = clock.nowMillis())
            }
        }
    }
}
