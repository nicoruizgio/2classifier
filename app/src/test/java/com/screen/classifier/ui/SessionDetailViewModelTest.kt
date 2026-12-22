package com.screen.classifier.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit
import com.screen.classifier.export.SessionCsvExporter
import com.screen.classifier.session.SessionClassificationWorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionDetailViewModelTest {

    private lateinit var database: AppDatabase
    private lateinit var sessionRepository: SessionRepository
    private lateinit var contentUnitRepository: ContentUnitRepository
    private lateinit var classificationRepository: SessionClassificationRepository
    private lateinit var csvExporter: SessionCsvExporter
    private lateinit var modelDir: File
    private lateinit var classifierManager: ClassifierManager

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        classificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
        csvExporter = SessionCsvExporter(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
        )
        modelDir = File(context.cacheDir, "session_detail_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        classifierManager = ClassifierManager(LocalModelStore(modelDir))
    }

    @After
    fun tearDown() {
        database.close()
        modelDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun exposesSessionUnitsThresholdFilteringAndSearchWithoutLabeling() = runBlocking {
        withTimeout(10_000L) {
        val session = sessionRepository.startSession(startedAtMillis = 1_700_000_000_000L)
        contentUnitRepository.recordContentUnits(
            sessionId = session.id,
            units = listOf(
                ParsedContentUnit(ContentType.FEED_POST, "Parliament passes tax bill", "news", false),
                ParsedContentUnit(ContentType.REEL, "Sourdough bread tutorial", "baker", false),
                ParsedContentUnit(ContentType.COMMENT, "Interesting policy shift", "reader", false),
            ),
            capturedAtMillis = 1_700_000_010_000L,
        )
        val units = contentUnitRepository.getContentUnitsForSession(session.id)

        val runId = classificationRepository.createQueuedRun(
            sessionId = session.id,
            modelName = "mdeberta-v3-int8",
            hypothesisTemplate = "This text is about {}.",
            labels = listOf("politics"),
            totalUnits = units.size,
        )
        classificationRepository.markRunRunning(runId, units.size)
        classificationRepository.recordUnitScores(
            runId = runId,
            sessionId = session.id,
            contentUnitId = units[0].id,
            scores = listOf(LabelScore("politics", 0.90f)),
            processedUnitsCount = 1,
        )
        classificationRepository.recordUnitScores(
            runId = runId,
            sessionId = session.id,
            contentUnitId = units[1].id,
            scores = listOf(LabelScore("politics", 0.15f)),
            processedUnitsCount = 2,
        )
        classificationRepository.recordUnitScores(
            runId = runId,
            sessionId = session.id,
            contentUnitId = units[2].id,
            scores = listOf(LabelScore("politics", 0.60f)),
            processedUnitsCount = 3,
        )
        classificationRepository.markRunCompleted(runId, units.size, units.size)

        val fakeScheduler = object : SessionClassificationWorkScheduler {
            override suspend fun enqueueClassification(
                sessionId: Long,
                modelName: String,
                candidateLabels: List<String>,
                hypothesisTemplate: String,
            ): Long = 0L

            override suspend fun cancelClassification(sessionId: Long) = Unit
        }

        val viewModel = SessionDetailViewModel(
            sessionId = session.id,
            sessionRepository = sessionRepository,
            contentUnitRepository = contentUnitRepository,
            classificationRepository = classificationRepository,
            workScheduler = fakeScheduler,
            classifierManager = classifierManager,
            csvExporter = csvExporter,
        )

        val initial = viewModel.uiState.first { it.session != null && it.scoredUnitCount == 3 }
        assertNotNull(initial.session)
        assertEquals(3, initial.allUnits.size)
        assertEquals(2, initial.positiveUnitCount)
        assertEquals(1, initial.negativeUnitCount)

        // Raise threshold to 0.75 -> only unit 0 remains positive
        viewModel.updateConfidenceThreshold(0.75f)
        viewModel.selectResultFilter(ClassificationResultFilter.PredictedPositive)
        val filtered = viewModel.uiState.first {
            it.confidenceThreshold == 0.75f &&
                it.resultFilter == ClassificationResultFilter.PredictedPositive &&
                it.filteredUnits.size == 1
        }
        assertEquals(1, filtered.positiveUnitCount)
        assertEquals(2, filtered.negativeUnitCount)
        assertEquals(units[0].id, filtered.filteredUnits.single().unit.id)

        // Type filter + search
        viewModel.selectResultFilter(ClassificationResultFilter.All)
        viewModel.selectType(ContentType.REEL)
        val reelFiltered = viewModel.uiState.first {
            it.selectedType == ContentType.REEL && it.filteredUnits.size == 1
        }
        assertEquals(units[1].id, reelFiltered.filteredUnits.single().unit.id)
        }
    }
}
