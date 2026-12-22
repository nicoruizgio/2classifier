package com.screen.classifier.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.accessibility.AccessibilityNodeSnapshot
import com.screen.classifier.accessibility.AccessibilitySnapshotSerializer
import com.screen.classifier.accessibility.AccessibilityTreeSnapshot
import com.screen.classifier.accessibility.InstagramContentParser
import com.screen.classifier.accessibility.NodeBounds
import com.screen.classifier.accessibility.PackageFilter
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.ContentType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstagramCapturePipelineTest {

    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var fakeClock: FakeClock
    private lateinit var coordinator: SessionCoordinator

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        fakeClock = FakeClock(initialMillis = 1_700_000_000_000L)
        coordinator = SessionCoordinator(
            sessionRepository = sessionRepository,
            clock = fakeClock,
            contentUnitRepository = contentUnitRepository,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun replaysRealInspectorDumpsAndExtractsFeedPostsReelsAndComments() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)

        val realDumpNames = listOf(
            "ig_dump_20261222_112705_787.json",
            "ig_dump_20261222_112711_105.json",
            "ig_dump_20261222_112715_245.json",
            "ig_dump_20261222_112719_068.json",
            "ig_dump_20261222_112723_817.json",
            "ig_dump_20261222_112727_016.json",
            "ig_dump_20261222_112734_910.json",
            "ig_dump_20261222_112739_040.json",
            "ig_dump_20261222_112739_837.json",
            "ig_dump_20261222_112814_785.json",
            "ig_dump_20261222_112816_705.json",
            "ig_dump_20261222_112818_598.json",
            "ig_dump_20261222_112822_495.json",
            "ig_dump_20261222_112845_898.json",
        )

        for (dumpName in realDumpNames) {
            coordinator.onInstagramSnapshot(loadRealDump(dumpName))
        }

        val sessions = sessionRepository.getAllSessions()
        assertEquals(1, sessions.size)
        val session = sessions.single()
        val units = contentUnitRepository.getContentUnitsForSession(session.id)

        assertEquals(units.size, session.contentUnitCount)

        val feedPosts = units.filter { it.contentType == ContentType.FEED_POST }
        val reels = units.filter { it.contentType == ContentType.REEL }
        val comments = units.filter { it.contentType == ContentType.COMMENT }

        // Feed Post (Photo by DW News): Carles Puigdemont, expanded in place and deduplicated across scroll dumps.
        assertEquals(1, feedPosts.size)
        assertEquals("dwnews", feedPosts.single().authorHandle)
        assertTrue(feedPosts.single().text.contains("Carles Puigdemont has returned to Spain"))

        // Reels (video_container / Reel by): liamcarps1, bjornvonmorgenstern, dwnews Yemen, jumanjimovie, dwnews Houston.
        assertEquals(5, reels.size)
        assertTrue(reels.any { it.authorHandle == "liamcarps1" && it.text.contains("Secret Santa in Germany") })
        assertTrue(reels.any { it.authorHandle == "bjornvonmorgenstern" && it.text.contains("Familien-Crowdwork") })
        assertTrue(reels.any { it.authorHandle == "dwnews" && it.text.contains("repelled a fresh Houthi offensive") })
        assertTrue(reels.any { it.authorHandle == "jumanjimovie" && it.text.contains("#Jumanji: Open World") })
        assertTrue(reels.any { it.authorHandle == "dwnews" && it.text.contains("petrochemical plant east of Houston") })

        // Standalone Comments: inline preview comments + comments sheet, deduplicated.
        assertTrue("Expected at least 10 deduplicated comments, got ${comments.size}", comments.size >= 10)
        assertTrue(comments.any { it.authorHandle == "dwnews" && it.text.contains("For more on the story, see link in bio.") })
        assertTrue(comments.any { it.authorHandle == "jareddavismusic" && it.text.contains("recycle our soda cans") })
        assertTrue(comments.any { it.authorHandle == "indy_110" && it.text.contains("blame it on windmills") })
        assertTrue(comments.any { it.authorHandle == "nicholascorbiscello" && it.text.contains("Lack of regulations") })

        // The dwnews comment appeared both inline in the feed (112816_705) and in the Comments sheet (112818_598)
        // and must be deduplicated to exactly 1 row.
        val dwnewsOilComments = comments.filter {
            it.authorHandle == "dwnews" && it.text.startsWith("Officials said oil used to regulate temperatures")
        }
        assertEquals(1, dwnewsOilComments.size)
    }

    @Test
    fun truncatedFeedPostCaptionCapturedImmediatelyAndUpdatedInPlaceWhenExpanded() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val sessionId = coordinator.activeSession()!!.id

        // 1. Capture truncated Feed Post caption first (Photo by DW News — Puigdemont).
        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112734_910.json"))
        val afterTruncated = contentUnitRepository.getContentUnitsForSession(sessionId)
            .filter { it.contentType == ContentType.FEED_POST }
        assertEquals(1, afterTruncated.size)
        val initialUnit = afterTruncated.single()
        assertEquals("dwnews", initialUnit.authorHandle)
        assertTrue(initialUnit.text.endsWith("more"))

        // 2. Capture expanded Feed Post caption in the same Session -> updated in place (same ID).
        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112739_040.json"))
        val afterExpanded = contentUnitRepository.getContentUnitsForSession(sessionId)
            .filter { it.contentType == ContentType.FEED_POST }
        assertEquals(1, afterExpanded.size)
        val expandedUnit = afterExpanded.single()
        assertEquals(initialUnit.id, expandedUnit.id)
        assertTrue(expandedUnit.text.contains("Carles Puigdemont has returned to Spain"))
        assertFalse(expandedUnit.text.endsWith("more"))

        // 3. Replaying the truncated snapshot again (scrolling back) must not overwrite or duplicate.
        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112734_910.json"))
        val afterScrollBack = contentUnitRepository.getContentUnitsForSession(sessionId)
            .filter { it.contentType == ContentType.FEED_POST }
        assertEquals(1, afterScrollBack.size)
        assertEquals(expandedUnit.text, afterScrollBack.single().text)
    }

    @Test
    fun truncatedReelCaptionUpdatesInPlaceWhenExpanded() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val sessionId = coordinator.activeSession()!!.id

        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112723_817.json"))
        val initialReel = contentUnitRepository.getContentUnitsForSession(sessionId)
            .single { it.contentType == ContentType.REEL && it.authorHandle == "jumanjimovie" }
        assertTrue(initialReel.text.endsWith("more"))

        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112727_016.json"))
        val jumanjiReelsAfterExpand = contentUnitRepository.getContentUnitsForSession(sessionId)
            .filter { it.contentType == ContentType.REEL && it.authorHandle == "jumanjimovie" }
        assertEquals(1, jumanjiReelsAfterExpand.size)
        assertEquals(initialReel.id, jumanjiReelsAfterExpand.single().id)
        assertTrue(jumanjiReelsAfterExpand.single().text.contains("#Jumanji: Open World is in theatres in ONE WEEK."))
    }

    @Test
    fun samePostInDifferentSessionsCreatesDistinctContentUnits() = runTest {
        val puigdemontDump = loadRealDump("ig_dump_20261222_112739_040.json")

        // Session 1
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val session1Id = coordinator.activeSession()!!.id
        coordinator.onInstagramSnapshot(puigdemontDump)
        // Replaying inside the same Session deduplicates.
        coordinator.onInstagramSnapshot(puigdemontDump)
        fakeClock.advanceBy(10_000L)
        coordinator.onWindowStateChanged("com.android.launcher3")

        // Session 2
        fakeClock.advanceBy(5_000L)
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val session2Id = coordinator.activeSession()!!.id
        assertNotEquals(session1Id, session2Id)
        coordinator.onInstagramSnapshot(puigdemontDump)

        val session1Units = contentUnitRepository.getContentUnitsForSession(session1Id)
        val session2Units = contentUnitRepository.getContentUnitsForSession(session2Id)

        // Dump contains 1 Feed Post + 1 inline preview Comment = 2 Content Units per Session.
        assertEquals(2, session1Units.size)
        assertEquals(2, session2Units.size)
        assertNotEquals(session1Units[0].id, session2Units[0].id)
        assertEquals(session1Units.map { it.text }, session2Units.map { it.text })

        val observedSessions = sessionRepository.observeSessions().first()
        assertEquals(2, observedSessions.size)
        assertEquals(2, observedSessions[0].contentUnitCount)
        assertEquals(2, observedSessions[1].contentUnitCount)
    }

    @Test
    fun detectsSponsoredFeedPostFullScreenReelAndCommentReply() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val sessionId = coordinator.activeSession()!!.id

        val sponsoredPostSnapshot = AccessibilityTreeSnapshot(
            capturedAtMillis = 1_700_000_001_000L,
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            eventType = "TYPE_WINDOW_CONTENT_CHANGED",
            eventClassName = "android.widget.FrameLayout",
            root = node(
                className = "androidx.recyclerview.widget.RecyclerView",
                viewId = "android:id/list",
                children = listOf(
                    node(
                        className = "android.view.ViewGroup",
                        viewId = "com.instagram.android:id/row_feed_profile_header",
                        children = listOf(
                            node(
                                className = "android.widget.Button",
                                viewId = "com.instagram.android:id/row_feed_photo_profile_name",
                                text = "civic_pac_official",
                            ),
                            node(
                                className = "android.widget.Button",
                                viewId = "com.instagram.android:id/secondary_label",
                                text = "Sponsored",
                            ),
                        ),
                    ),
                    node(
                        className = "android.view.ViewGroup",
                        viewId = "com.instagram.android:id/row_feed_view_group_buttons",
                        children = listOf(
                            node(
                                className = "com.instagram.ui.widget.textview.IgTextLayoutView",
                                text = "civic_pac_official Vote yes on the clean transit ballot measure this November.",
                                children = listOf(
                                    node(
                                        className = "android.widget.Button",
                                        contentDescription = "civic_pac_official",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val fullScreenReelSnapshot = AccessibilityTreeSnapshot(
            capturedAtMillis = 1_700_000_002_000L,
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            eventType = "TYPE_WINDOW_CONTENT_CHANGED",
            eventClassName = "android.widget.FrameLayout",
            root = node(
                className = "android.widget.FrameLayout",
                viewId = "com.instagram.android:id/clips_viewer_view_pager2",
                children = listOf(
                    node(
                        className = "android.widget.TextView",
                        viewId = "com.instagram.android:id/clips_author_username",
                        text = "eu_policy_watch",
                    ),
                    node(
                        className = "android.widget.TextView",
                        viewId = "com.instagram.android:id/clips_caption_component",
                        text = "Breaking down the new EU AI Act compliance timeline.",
                    ),
                ),
            ),
        )

        val commentReplySnapshot = AccessibilityTreeSnapshot(
            capturedAtMillis = 1_700_000_003_000L,
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            eventType = "TYPE_WINDOW_CONTENT_CHANGED",
            eventClassName = "android.widget.FrameLayout",
            root = node(
                className = "android.widget.FrameLayout",
                viewId = "com.instagram.android:id/bottom_sheet_container",
                children = listOf(
                    node(
                        className = "android.widget.TextView",
                        viewId = "row_comment_textview_comment",
                        text = "@jareddavismusic Totally agree, industrial oversight matters way more.",
                        contentDescription = "reply_user_42 said @jareddavismusic Totally agree, industrial oversight matters way more.",
                    ),
                ),
            ),
        )

        coordinator.onInstagramSnapshot(sponsoredPostSnapshot)
        coordinator.onInstagramSnapshot(fullScreenReelSnapshot)
        coordinator.onInstagramSnapshot(commentReplySnapshot)

        val units = contentUnitRepository.getContentUnitsForSession(sessionId)
        assertEquals(3, units.size)

        val sponsored = units.single { it.contentType == ContentType.FEED_POST }
        assertTrue(sponsored.isSponsored)
        assertEquals("civic_pac_official", sponsored.authorHandle)
        assertEquals("Vote yes on the clean transit ballot measure this November.", sponsored.text)

        val reel = units.single { it.contentType == ContentType.REEL }
        assertFalse(reel.isSponsored)
        assertEquals("eu_policy_watch", reel.authorHandle)
        assertEquals("Breaking down the new EU AI Act compliance timeline.", reel.text)

        val reply = units.single { it.contentType == ContentType.COMMENT }
        assertEquals("reply_user_42", reply.authorHandle)
        assertTrue(reply.text.startsWith("@jareddavismusic Totally agree"))
    }

    @Test
    fun nonInstagramSnapshotsAreStrictlyIgnored() = runTest {
        val nonIgSnapshot = AccessibilityTreeSnapshot(
            capturedAtMillis = 1_700_000_005_000L,
            packageName = "com.whatsapp",
            eventType = "TYPE_WINDOW_CONTENT_CHANGED",
            eventClassName = "android.widget.FrameLayout",
            root = node(
                className = "android.widget.TextView",
                viewId = "row_comment_textview_comment",
                text = "Private WhatsApp message",
            ),
        )

        assertTrue(InstagramContentParser.parse(nonIgSnapshot).isEmpty())
        assertEquals(0, coordinator.onInstagramSnapshot(nonIgSnapshot))
        assertTrue(sessionRepository.getAllSessions().isEmpty())
    }

    @Test
    fun deletingSessionCascadesToItsContentUnits() = runTest {
        coordinator.onWindowStateChanged(PackageFilter.INSTAGRAM_PACKAGE_NAME)
        val sessionId = coordinator.activeSession()!!.id
        coordinator.onInstagramSnapshot(loadRealDump("ig_dump_20261222_112739_040.json"))

        assertEquals(2, contentUnitRepository.getContentUnitsForSession(sessionId).size)

        sessionRepository.deleteSession(sessionId)

        assertTrue(contentUnitRepository.getContentUnitsForSession(sessionId).isEmpty())
    }

    private fun loadRealDump(fileName: String): AccessibilityTreeSnapshot {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("inspector_dumps/$fileName"),
        ) { "Missing test resource inspector_dumps/$fileName" }
        val rawJson = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return AccessibilitySnapshotSerializer.fromJson(rawJson)
    }

    private fun node(
        className: String,
        viewId: String? = null,
        text: String? = null,
        contentDescription: String? = null,
        children: List<AccessibilityNodeSnapshot> = emptyList(),
    ): AccessibilityNodeSnapshot = AccessibilityNodeSnapshot(
        className = className,
        viewIdResourceName = viewId,
        text = text,
        contentDescription = contentDescription,
        boundsInScreen = NodeBounds(0, 0, 1080, 200),
        isVisibleToUser = true,
        isClickable = false,
        isScrollable = false,
        isCheckable = false,
        isChecked = false,
        isEnabled = true,
        children = children,
    )

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis: Long = initialMillis

        override fun nowMillis(): Long = currentMillis

        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
