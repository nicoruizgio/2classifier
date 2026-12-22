package com.screen.classifier.export

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionCsvExporterTest {

    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var exporter: SessionCsvExporter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        exporter = SessionCsvExporter(contentUnitRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun exportsSingleSessionWithAllRequiredColumnsAndSpecialCharacterEscaping() = runTest {
        val session1 = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        val session2 = sessionRepository.startSession(startedAtMillis = 1_700_000_100_000L)

        contentUnitRepository.recordContentUnits(
            sessionId = session1.id,
            units = listOf(
                ParsedContentUnit(
                    contentType = ContentType.FEED_POST,
                    text = "Breaking: \"Tax Reform\", says PM!\nLine 2 with café & emoji 🗳️",
                    authorHandle = "news_daily",
                    isSponsored = false,
                ),
                ParsedContentUnit(
                    contentType = ContentType.REEL,
                    text = "Sponsored reel, check link in bio",
                    authorHandle = "brand_ad",
                    isSponsored = true,
                ),
                ParsedContentUnit(
                    contentType = ContentType.COMMENT,
                    text = "Great point!",
                    authorHandle = null,
                    isSponsored = false,
                ),
            ),
            capturedAtMillis = 1_700_000_005_000L,
        )

        // Add a unit in session 2 to verify single-session export excludes other sessions.
        contentUnitRepository.recordContentUnits(
            sessionId = session2.id,
            units = listOf(
                ParsedContentUnit(
                    contentType = ContentType.FEED_POST,
                    text = "Session two content",
                    authorHandle = "other_user",
                    isSponsored = false,
                ),
            ),
            capturedAtMillis = 1_700_000_105_000L,
        )

        val session1Units = contentUnitRepository.getContentUnitsForSession(session1.id)
        val metadata = mapOf(
            session1Units[0].id to SessionUnitExportMetadata(
                predictedLabels = listOf("political", "economy"),
                labelScores = mapOf("political" to 0.91234f, "economy" to 0.785f),
                groundTruthLabels = listOf("political"),
            ),
        )

        val csv = exporter.exportSessionCsv(session1.id, metadataByUnitId = metadata)
        val rows = parseRfc4180(csv)

        assertEquals(4, rows.size) // 1 header + 3 units
        assertEquals(
            listOf(
                "unit_id",
                "session_id",
                "content_type",
                "author_handle",
                "is_sponsored",
                "captured_at",
                "text",
                "predicted_labels",
                "scores",
                "ground_truth_labels",
            ),
            rows[0],
        )

        // Row 1: multiline + quotes + commas + UTF-8 + metadata
        assertEquals(session1Units[0].id.toString(), rows[1][0])
        assertEquals(session1.id.toString(), rows[1][1])
        assertEquals("FEED_POST", rows[1][2])
        assertEquals("news_daily", rows[1][3])
        assertEquals("false", rows[1][4])
        assertEquals("2023-11-14T22:13:25Z", rows[1][5])
        assertEquals("Breaking: \"Tax Reform\", says PM!\nLine 2 with café & emoji 🗳️", rows[1][6])
        assertEquals("political;economy", rows[1][7])
        assertEquals("economy=0.7850;political=0.9123", rows[1][8])
        assertEquals("political", rows[1][9])

        // Row 2: sponsored Reel with comma in text
        assertEquals(session1Units[1].id.toString(), rows[2][0])
        assertEquals("REEL", rows[2][2])
        assertEquals("brand_ad", rows[2][3])
        assertEquals("true", rows[2][4])
        assertEquals("Sponsored reel, check link in bio", rows[2][6])
        assertEquals("", rows[2][7])
        assertEquals("", rows[2][8])
        assertEquals("", rows[2][9])

        // Row 3: Comment with null author
        assertEquals(session1Units[2].id.toString(), rows[3][0])
        assertEquals("COMMENT", rows[3][2])
        assertEquals("", rows[3][3])
        assertEquals("Great point!", rows[3][6])
    }

    @Test
    fun exportsAllSessionsToUtf8StreamOrderedBySessionAndTimestamp() = runTest {
        val session1 = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        val session2 = sessionRepository.startSession(startedAtMillis = 1_700_000_050_000L)

        contentUnitRepository.recordContentUnits(
            sessionId = session1.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "First session post", "alice", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        contentUnitRepository.recordContentUnits(
            sessionId = session2.id,
            units = listOf(
                ParsedContentUnit(ContentType.COMMENT, "Second session \"quoted\" comment", "bob", false),
            ),
            capturedAtMillis = 1_700_000_060_000L,
        )

        val out = ByteArrayOutputStream()
        val exportedCount = exporter.writeAllSessionsCsv(out)
        assertEquals(2, exportedCount)

        val csv = out.toString(Charsets.UTF_8.name())
        val rows = parseRfc4180(csv)
        assertEquals(3, rows.size)
        assertEquals(session1.id.toString(), rows[1][1])
        assertEquals("First session post", rows[1][6])
        assertEquals(session2.id.toString(), rows[2][1])
        assertEquals("Second session \"quoted\" comment", rows[2][6])
    }

    @Test
    fun exportsHeaderOnlyForEmptySession() = runTest {
        val emptySession = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        val csv = exporter.exportSessionCsv(emptySession.id)
        val rows = parseRfc4180(csv)
        assertEquals(1, rows.size)
        assertEquals(SessionCsvExporter.COLUMNS, rows[0])
        assertTrue(csv.endsWith("\n"))
    }

    private fun parseRfc4180(csv: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < csv.length) {
            val ch = csv[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < csv.length && csv[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    '\r' -> Unit
                    else -> field.append(ch)
                }
            }
            i++
        }

        if (currentRow.isNotEmpty() || field.isNotEmpty()) {
            currentRow.add(field.toString())
            rows.add(currentRow.toList())
        }
        return rows
    }
}
