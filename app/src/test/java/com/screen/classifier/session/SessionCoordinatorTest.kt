package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.accessibility.PackageFilter
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionCoordinatorTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: SessionRepository
    private lateinit var fakeClock: FakeClock
    private lateinit var coordinator: SessionCoordinator

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = SessionRepository(database.sessionDao())
        fakeClock = FakeClock(initialMillis = 1_000_000L)
        coordinator = SessionCoordinator(repository, fakeClock)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun foregroundingInstagramStartsSessionAndLeavingImmediatelyEndsIt() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)

        val active = coordinator.activeSession()
        assertNotNull(active)
        assertEquals(1_000_000L, active!!.startedAtMillis)
        assertNull(active.endedAtMillis)
        assertTrue(active.isActive)

        fakeClock.advanceBy(45_000L)
        coordinator.onWindowStateChanged("com.google.android.apps.nexuslauncher")

        assertNull(coordinator.activeSession())
        val sessions = repository.getAllSessions()
        assertEquals(1, sessions.size)
        assertEquals(1_000_000L, sessions[0].startedAtMillis)
        assertEquals(1_045_000L, sessions[0].endedAtMillis)
        assertEquals(45_000L, sessions[0].durationMillis(nowMillis = 2_000_000L))
        assertFalse(sessions[0].isActive)
    }

    @Test
    fun returningToInstagramEvenOneMillisecondLaterCreatesDistinctSessionWithZeroGracePeriod() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(10_000L)
        coordinator.onWindowStateChanged("com.whatsapp")

        // Return to Instagram 1 ms later — must start a new Session, never merge.
        fakeClock.advanceBy(1L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(5_000L)
        coordinator.onWindowStateChanged("com.android.launcher3")

        val sessions = repository.getAllSessions()
        assertEquals(2, sessions.size)

        // Newest first (chronological descending).
        val secondSession = sessions[0]
        val firstSession = sessions[1]

        assertEquals(1_010_001L, secondSession.startedAtMillis)
        assertEquals(1_015_001L, secondSession.endedAtMillis)

        assertEquals(1_000_000L, firstSession.startedAtMillis)
        assertEquals(1_010_000L, firstSession.endedAtMillis)
    }

    @Test
    fun repeatedInstagramEventsWhileActiveDoNotCreateDuplicateSessions() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(2_000L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(3_000L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)

        val sessions = repository.getAllSessions()
        assertEquals(1, sessions.size)
        assertEquals(1_000_000L, sessions[0].startedAtMillis)
        assertNull(sessions[0].endedAtMillis)
    }

    @Test
    fun nonInstagramTransitionsNeverCreateSessions() = runTest {
        coordinator.onWindowStateChanged("com.google.android.apps.nexuslauncher")
        fakeClock.advanceBy(5_000L)
        coordinator.onWindowStateChanged("com.android.chrome")
        fakeClock.advanceBy(5_000L)
        coordinator.onWindowStateChanged("com.android.settings")

        assertTrue(repository.getAllSessions().isEmpty())
        assertNull(coordinator.activeSession())
    }

    @Test
    fun nullOrBlankPackageNamesAreIgnored() = runTest {
        coordinator.onWindowStateChanged(null)
        coordinator.onWindowStateChanged("   ")
        assertTrue(repository.getAllSessions().isEmpty())

        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(2_000L)
        coordinator.onWindowStateChanged(null)
        coordinator.onWindowStateChanged("")

        val active = coordinator.activeSession()
        assertNotNull(active)
        assertEquals(1_000_000L, active!!.startedAtMillis)
    }

    @Test
    fun screenOffAndServiceDisconnectImmediatelyCloseActiveSession() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(7_000L)
        coordinator.onScreenOff()

        assertNull(coordinator.activeSession())
        assertEquals(1_007_000L, repository.getAllSessions().single().endedAtMillis)

        fakeClock.advanceBy(3_000L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(4_000L)
        coordinator.onServiceDisconnected()

        assertNull(coordinator.activeSession())
        val sessions = repository.getAllSessions()
        assertEquals(2, sessions.size)
        assertEquals(1_014_000L, sessions[0].endedAtMillis)
    }

    @Test
    fun deletingSessionRemovesItFromRoomAndObservedFlow() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(1_000L)
        coordinator.onWindowStateChanged("com.android.launcher3")

        fakeClock.advanceBy(1_000L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        fakeClock.advanceBy(2_000L)
        coordinator.onWindowStateChanged("com.android.launcher3")

        val beforeDelete = repository.observeSessions().first()
        assertEquals(2, beforeDelete.size)

        repository.deleteSession(beforeDelete[0].id)

        val afterDelete = repository.observeSessions().first()
        assertEquals(1, afterDelete.size)
        assertEquals(beforeDelete[1].id, afterDelete[0].id)
    }

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis: Long = initialMillis

        override fun nowMillis(): Long = currentMillis

        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
