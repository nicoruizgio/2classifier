package com.screen.classifier.evaluation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.EvaluationClassificationStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
class EvaluationDatasetAndRunnerTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var repository: EvaluationDatasetRepository
    private lateinit var fakeClock: FakeClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeClock = FakeClock(initialMillis = 1_700_000_000_000L)
        repository = EvaluationDatasetRepository(
            dao = database.evaluationDatasetDao(),
            clock = fakeClock,
        )
    }

    @After
    fun tearDown() {
        EvaluationClassificationWorker.resetDependenciesProvider()
        database.close()
    }

    @Test
    fun importsPersistsAndDeletesEvaluationDatasetWithCascade() = runTest {
        val csv = """
            text,labels
            "Congress votes on energy bill.",political;economy
            "Recipe for homemade ramen.",
            "Mayor announces housing plan.",political
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset

        val datasetId = repository.importDataset(
            name = "Benchmark A",
            sourceFileName = "benchmark_a.csv",
            parsed = parsed,
        )

        val datasets = repository.observeDatasets().first()
        assertEquals(1, datasets.size)
        val stored = datasets.single()
        assertEquals(datasetId, stored.id)
        assertEquals("Benchmark A", stored.name)
        assertEquals("benchmark_a.csv", stored.sourceFileName)
        assertEquals(3, stored.unitCount)
        assertEquals(listOf("political", "economy"), stored.candidateLabels)
        assertEquals(EvaluationClassificationStatus.NOT_CLASSIFIED, stored.classificationStatus)
        assertEquals(1_700_000_000_000L, stored.importedAtMillis)

        val units = repository.getUnits(datasetId)
        assertEquals(3, units.size)
        assertEquals(listOf("political", "economy"), units[0].groundTruthLabels)
        assertEquals(emptyList<String>(), units[1].groundTruthLabels)
        assertEquals(listOf("political"), units[2].groundTruthLabels)

        repository.deleteDataset(datasetId)
        assertTrue(repository.observeDatasets().first().isEmpty())
        assertTrue(repository.getUnits(datasetId).isEmpty())
        assertTrue(repository.getScores(datasetId).isEmpty())
    }

    @Test
    fun runnerClassifiesAllUnitsPersistsRawScoresAndReportsProgress() = runTest {
        val csv = """
            text,labels
            "Parliament passes tax law.",political;economy
            "Baking chocolate cookies.",
            "Central bank raises rates.",economy
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset(
            name = "Multi-label Eval",
            sourceFileName = "multilabel.csv",
            parsed = parsed,
        )

        val fakeClassifier = DeterministicFakeZeroShotClassifier()
        val runner = EvaluationClassificationRunner(
            repository = repository,
            classifier = fakeClassifier,
            clock = fakeClock,
        )

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        fakeClock.advanceBy(5_000L)
        val outcome = runner.run(datasetId) { completed, total ->
            progressEvents.add(completed to total)
        }

        assertTrue(outcome is EvaluationRunOutcome.Completed)
        val completed = outcome as EvaluationRunOutcome.Completed
        assertEquals(3, completed.completedUnits)
        assertEquals(3, completed.totalUnits)
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3), progressEvents)

        val updatedDataset = repository.getDataset(datasetId)
        assertNotNull(updatedDataset)
        assertEquals(EvaluationClassificationStatus.COMPLETED, updatedDataset!!.classificationStatus)
        assertEquals(3, updatedDataset.classifiedUnitCount)
        assertEquals(1_700_000_005_000L, updatedDataset.classifiedAtMillis)
        assertNull(updatedDataset.lastError)

        val units = repository.getUnits(datasetId)
        val scores = repository.getScores(datasetId)
        // 3 units x 2 candidate labels = 6 persisted raw probability scores.
        assertEquals(6, scores.size)

        val scoreByUnitAndLabel = scores.associateBy { it.unitId to it.label }
        assertEquals(0.92f, scoreByUnitAndLabel[units[0].id to "political"]!!.probability, 1e-4f)
        assertEquals(0.84f, scoreByUnitAndLabel[units[0].id to "economy"]!!.probability, 1e-4f)
        assertEquals(0.05f, scoreByUnitAndLabel[units[1].id to "political"]!!.probability, 1e-4f)
        assertEquals(0.05f, scoreByUnitAndLabel[units[1].id to "economy"]!!.probability, 1e-4f)
        assertEquals(0.05f, scoreByUnitAndLabel[units[2].id to "political"]!!.probability, 1e-4f)
        assertEquals(0.84f, scoreByUnitAndLabel[units[2].id to "economy"]!!.probability, 1e-4f)
    }

    @Test
    fun runnerSupportsCancellationAndMarksDatasetCancelled() = runTest {
        val csv = """
            text,labels
            "Parliament debate on policy.",1
            "Election poll results.",1
            "City budget proposal.",1
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Cancel Test", "cancel.csv", parsed)

        val firstUnitDone = CompletableDeferred<Unit>()
        val gateForSecondUnit = CompletableDeferred<Unit>()
        var callCount = 0

        val runner = EvaluationClassificationRunner(
            repository = repository,
            classifyUnit = { text, labels, template ->
                callCount++
                if (callCount == 2) {
                    firstUnitDone.complete(Unit)
                    gateForSecondUnit.await()
                }
                Result.success(
                    ZeroShotClassificationResult(
                        text = text,
                        hypothesisTemplate = template,
                        scores = labels.map { LabelScore(it, 0.8f) },
                    ),
                )
            },
            clock = fakeClock,
        )

        var caughtCancellation = false
        val job = launch {
            try {
                runner.run(datasetId)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        firstUnitDone.await()
        job.cancel()
        job.join()

        assertTrue(caughtCancellation)
        val updated = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.CANCELLED, updated.classificationStatus)
        assertEquals(1, updated.classifiedUnitCount)
        assertEquals(1, repository.getScores(datasetId).size)
    }

    @Test
    fun runnerRecordsFailureWhenClassifierErrors() = runTest {
        val csv = """
            text,labels
            "Parliament debate.",1
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Failure Test", "fail.csv", parsed)

        val runner = EvaluationClassificationRunner(
            repository = repository,
            classifyUnit = { _, _, _ ->
                Result.failure(IllegalStateException("ONNX model not loaded"))
            },
            clock = fakeClock,
        )

        val outcome = runner.run(datasetId)
        assertTrue(outcome is EvaluationRunOutcome.Failed)
        val updated = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.FAILED, updated.classificationStatus)
        assertEquals("ONNX model not loaded", updated.lastError)
    }

    @Test
    fun workManagerWorkerExecutesClassificationAndPersistsScores() = runTest {
        val csv = """
            text,labels
            "Parliament passes new election bill.",true
            "Cute puppy playing in the park.",false
        """.trimIndent()
        val parsed = (EvaluationCsvParser.parse(csv) as EvaluationCsvParseResult.Success).dataset
        val datasetId = repository.importDataset("Worker Eval", "worker.csv", parsed)

        val fakeClassifier = DeterministicFakeZeroShotClassifier()
        EvaluationClassificationWorker.dependenciesProvider = {
            EvaluationWorkerDependencies(
                repository = repository,
                classifyUnit = { text, labels, template ->
                    runCatching { fakeClassifier.classify(text, labels, template) }
                },
                clock = fakeClock,
            )
        }

        val worker = TestListenableWorkerBuilder<EvaluationClassificationWorker>(context)
            .setInputData(workDataOf(EvaluationClassificationWorker.KEY_DATASET_ID to datasetId))
            .build()

        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val output = (result as ListenableWorker.Result.Success).outputData
        assertEquals(datasetId, output.getLong(EvaluationClassificationWorker.KEY_DATASET_ID, -1L))
        assertEquals(2, output.getInt(EvaluationClassificationWorker.KEY_COMPLETED_UNITS, -1))
        assertEquals(2, output.getInt(EvaluationClassificationWorker.KEY_TOTAL_UNITS, -1))

        val storedDataset = repository.getDataset(datasetId)!!
        assertEquals(EvaluationClassificationStatus.COMPLETED, storedDataset.classificationStatus)
        assertEquals(2, storedDataset.classifiedUnitCount)
        assertEquals(2, repository.getScores(datasetId).size)
    }

    private class DeterministicFakeZeroShotClassifier : ZeroShotClassifier {
        override suspend fun classify(
            text: String,
            candidateLabels: List<String>,
            hypothesisTemplate: String,
        ): ZeroShotClassificationResult {
            val lower = text.lowercase()
            val scores = candidateLabels.map { label ->
                val prob = when (label.lowercase()) {
                    "political" -> if (lower.contains("parliament") || lower.contains("election")) 0.92f else 0.05f
                    "economy" -> if (lower.contains("tax") || lower.contains("bank") || lower.contains("rates")) 0.84f else 0.05f
                    else -> 0.50f
                }
                LabelScore(label = label, probability = prob)
            }
            return ZeroShotClassificationResult(
                text = text,
                hypothesisTemplate = hypothesisTemplate,
                scores = scores,
            )
        }

        override fun close() = Unit
    }

    private class FakeClock(initialMillis: Long) : Clock {
        private var currentMillis: Long = initialMillis

        override fun nowMillis(): Long = currentMillis

        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
