package com.screen.classifier.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classification.ClassifierConfiguration
import com.screen.classifier.classification.insertCompletedRun
import com.screen.classifier.classification.prediction
import com.screen.classifier.classification.scores
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ContentUnitLlmPrediction
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDatasetSourceType
import com.screen.classifier.domain.EvaluationLlmPrediction
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.SessionClassificationStatus
import com.screen.classifier.session.SessionRunStore
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppDatabaseMigrationTest {

    private lateinit var context: Context
    private lateinit var dbName: String
    private var migratedDb: AppDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "migration_test_${System.nanoTime()}.db"
    }

    @After
    fun tearDown() {
        migratedDb?.close()
        val dbFile = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
    }

    @Test
    fun migratesFromVersion5To6WithoutDataLossAndDefaultsExistingDatasetsToCsv() = runTest {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a real v5 SQLite database with pre-existing rows
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 5")
            db.execSQL(
                """
                CREATE TABLE `sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `started_at_millis` INTEGER NOT NULL,
                    `ended_at_millis` INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `content_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `author_handle` TEXT,
                    `is_sponsored` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_units_session_id` ON `content_units` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_datasets` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `source_file_name` TEXT,
                    `imported_at_millis` INTEGER NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `classification_status` TEXT NOT NULL,
                    `classified_unit_count` INTEGER NOT NULL,
                    `classified_at_millis` INTEGER,
                    `last_error` TEXT
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `ground_truth_labels` TEXT NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_scores_unit_id_label` ON `evaluation_scores` (`unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `session_classification_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `labels` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_ground_truth` (
                    `content_unit_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `labels` TEXT NOT NULL,
                    `labeled_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`content_unit_id`),
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)",
            )

            // Insert pre-existing v5 data
            db.execSQL(
                "INSERT INTO `sessions` (`id`, `started_at_millis`, `ended_at_millis`) VALUES (1, 1700000000000, 1700000060000)",
            )
            db.execSQL(
                "INSERT INTO `content_units` (`id`, `session_id`, `content_type`, `text`, `author_handle`, `is_sponsored`, `captured_at_millis`) VALUES (10, 1, 'FEED_POST', 'Election debate', 'news', 0, 1700000010000)",
            )
            db.execSQL(
                "INSERT INTO `content_unit_ground_truth` (`content_unit_id`, `session_id`, `labels`, `labeled_at_millis`) VALUES (10, 1, 'politics', 1700000020000)",
            )
            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`)
                VALUES (100, 'Legacy CSV', 'legacy.csv', 1700000030000, 'politics', 'This text is about {}.', 'NOT_CLASSIFIED', 0, NULL, NULL)
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`) VALUES (200, 100, 0, 'Legacy row', 'politics')",
            )
        }

        // Open through Room with every migration (no destructive fallback)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val evalRepo = EvaluationDatasetRepository(db.evaluationDatasetDao())
        val sessionRepo = SessionRepository(db.sessionDao())
        val contentUnitRepo = ContentUnitRepository(db.contentUnitDao())
        val gtRepo = GroundTruthRepository(db.contentUnitGroundTruthDao(), contentUnitRepo)

        // Existing CSV dataset migrated cleanly with source_type = CSV
        val legacy = evalRepo.getDataset(100L)
        assertNotNull(legacy)
        assertEquals(EvaluationDatasetSourceType.CSV, legacy!!.sourceType)
        assertEquals(1, legacy.unitCount)
        assertEquals(1, legacy.labeledUnitCount)
        assertEquals(0, legacy.sessionCount)

        // Create a Session-backed Evaluation Dataset referencing existing Session #1
        val sessionDatasetId = evalRepo.createSessionDataset(
            name = "Migrated Session Dataset",
            sessionIds = listOf(1L),
            candidateLabels = listOf("politics"),
        )
        val created = evalRepo.getDataset(sessionDatasetId)!!
        assertEquals(EvaluationDatasetSourceType.SESSIONS, created.sourceType)
        assertEquals(1, created.sessionCount)
        assertEquals(1, created.unitCount)
        assertEquals(1, created.labeledUnitCount)

        // Record dataset-scoped score and verify dataset deletion preserves Session and ground truth
        evalRepo.recordSessionUnitScores(
            datasetId = sessionDatasetId,
            contentUnitId = 10L,
            scores = listOf(LabelScore("politics", 0.91f)),
            completedUnitsCount = 1,
        )
        assertEquals(1, evalRepo.getSessionDatasetScores(sessionDatasetId).size)

        evalRepo.deleteDataset(sessionDatasetId)
        assertTrue(evalRepo.getSessionDatasetScores(sessionDatasetId).isEmpty())
        assertEquals(1, sessionRepo.getAllSessions().size)
        assertEquals(listOf("politics"), gtRepo.getForSession(1L)[10L]?.labels)
    }

    @Test
    fun migratesFromVersion6To7PreservingEmptyCsvRowsAsExplicitNegative() = runTest {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 6")
            db.execSQL(
                """
                CREATE TABLE `sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `started_at_millis` INTEGER NOT NULL,
                    `ended_at_millis` INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `content_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `author_handle` TEXT,
                    `is_sponsored` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_units_session_id` ON `content_units` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_datasets` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `source_file_name` TEXT,
                    `imported_at_millis` INTEGER NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `classification_status` TEXT NOT NULL,
                    `classified_unit_count` INTEGER NOT NULL,
                    `classified_at_millis` INTEGER,
                    `last_error` TEXT,
                    `source_type` TEXT NOT NULL DEFAULT 'CSV'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `ground_truth_labels` TEXT NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_scores_unit_id_label` ON `evaluation_scores` (`unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `session_classification_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `labels` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_ground_truth` (
                    `content_unit_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `labels` TEXT NOT NULL,
                    `labeled_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`content_unit_id`),
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_dataset_sessions` (
                    `dataset_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `added_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`dataset_id`, `session_id`),
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_dataset_id` ON `evaluation_dataset_sessions` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_session_id` ON `evaluation_dataset_sessions` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_content_unit_scores_dataset_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`dataset_id`, `content_unit_id`, `label`)",
            )

            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`, `source_type`)
                VALUES (100, 'Existing CSV', 'existing.csv', 1700000030000, 'politics', 'This text is about {}.', 'NOT_CLASSIFIED', 0, NULL, NULL, 'CSV')
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`) VALUES (201, 100, 0, 'Election update', 'politics')",
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`) VALUES (202, 100, 1, 'Cat photo', '')",
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val evalRepo = EvaluationDatasetRepository(db.evaluationDatasetDao())
        val dataset = evalRepo.getDataset(100L)!!
        assertEquals(2, dataset.unitCount)
        assertEquals(2, dataset.labeledUnitCount)

        val units = evalRepo.getUnits(100L)
        assertEquals(2, units.size)
        assertTrue(units[0].isLabeled)
        assertEquals(listOf("politics"), units[0].groundTruthLabels)
        assertTrue(units[1].isLabeled)
        assertEquals(emptyList<String>(), units[1].groundTruthLabels)

        // Clearing row 202 transitions it to unlabeled and decrements labeledUnitCount
        evalRepo.clearCsvUnitGroundTruth(202L)
        val afterClear = evalRepo.getDataset(100L)!!
        assertEquals(1, afterClear.labeledUnitCount)
        val clearedUnit = evalRepo.getUnits(100L).first { it.id == 202L }
        assertEquals(false, clearedUnit.isLabeled)
    }

    @Test
    fun migratesFromVersion7To8AddingClassificationPromptsAndPreservingExistingData() = runTest {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 7")
            db.execSQL(
                """
                CREATE TABLE `sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `started_at_millis` INTEGER NOT NULL,
                    `ended_at_millis` INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `content_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `author_handle` TEXT,
                    `is_sponsored` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_units_session_id` ON `content_units` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_datasets` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `source_file_name` TEXT,
                    `imported_at_millis` INTEGER NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `classification_status` TEXT NOT NULL,
                    `classified_unit_count` INTEGER NOT NULL,
                    `classified_at_millis` INTEGER,
                    `last_error` TEXT,
                    `source_type` TEXT NOT NULL DEFAULT 'CSV'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `ground_truth_labels` TEXT NOT NULL,
                    `is_labeled` INTEGER NOT NULL DEFAULT 1,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_scores_unit_id_label` ON `evaluation_scores` (`unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `session_classification_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `labels` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_ground_truth` (
                    `content_unit_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `labels` TEXT NOT NULL,
                    `labeled_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`content_unit_id`),
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_dataset_sessions` (
                    `dataset_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `added_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`dataset_id`, `session_id`),
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_dataset_id` ON `evaluation_dataset_sessions` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_session_id` ON `evaluation_dataset_sessions` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_content_unit_scores_dataset_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`dataset_id`, `content_unit_id`, `label`)",
            )

            db.execSQL(
                "INSERT INTO `sessions` (`id`, `started_at_millis`, `ended_at_millis`) VALUES (1, 1700000000000, 1700000060000)",
            )
            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`, `source_type`)
                VALUES (100, 'V7 CSV', 'v7.csv', 1700000030000, 'politics', 'This text is about {}.', 'NOT_CLASSIFIED', 0, NULL, NULL, 'CSV')
                """.trimIndent(),
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val evalRepo = EvaluationDatasetRepository(db.evaluationDatasetDao())
        val sessionRepo = SessionRepository(db.sessionDao())
        val promptRepo = ClassificationPromptRepository(db.classificationPromptDao())

        // Pre-existing v7 rows survive untouched
        assertEquals(1, sessionRepo.getAllSessions().size)
        assertEquals("V7 CSV", evalRepo.getDataset(100L)?.name)

        // New Classification Prompt tables work cleanly after migration
        val created = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify whether the post is political.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        val loaded = promptRepo.getPrompt(created.id)
        assertNotNull(loaded)
        assertEquals("Political Binary", loaded!!.name)
        assertEquals("non-political", loaded.negativeClassLabel)
        assertEquals(2, loaded.classes.size)
    }

    @Test
    fun migratesFromVersion8To9CreatingInitialOnnxEvaluationRunsAndSupportingLlmRuns() = runTest {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 8")
            db.execSQL(
                """
                CREATE TABLE `sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `started_at_millis` INTEGER NOT NULL,
                    `ended_at_millis` INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `content_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `author_handle` TEXT,
                    `is_sponsored` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_units_session_id` ON `content_units` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_datasets` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `source_file_name` TEXT,
                    `imported_at_millis` INTEGER NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `classification_status` TEXT NOT NULL,
                    `classified_unit_count` INTEGER NOT NULL,
                    `classified_at_millis` INTEGER,
                    `last_error` TEXT,
                    `source_type` TEXT NOT NULL DEFAULT 'CSV'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `ground_truth_labels` TEXT NOT NULL,
                    `is_labeled` INTEGER NOT NULL DEFAULT 1,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_scores_unit_id_label` ON `evaluation_scores` (`unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `session_classification_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `labels` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `content_unit_ground_truth` (
                    `content_unit_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `labels` TEXT NOT NULL,
                    `labeled_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`content_unit_id`),
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_dataset_sessions` (
                    `dataset_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `added_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`dataset_id`, `session_id`),
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_dataset_id` ON `evaluation_dataset_sessions` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_dataset_sessions_session_id` ON `evaluation_dataset_sessions` (`session_id`)",
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)",
            )
            db.execSQL(
                "CREATE INDEX `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_evaluation_content_unit_scores_dataset_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`dataset_id`, `content_unit_id`, `label`)",
            )
            db.execSQL(
                """
                CREATE TABLE `classification_prompts` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `instructions` TEXT NOT NULL,
                    `negative_class_label` TEXT,
                    `created_at_millis` INTEGER NOT NULL,
                    `updated_at_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `classification_prompt_classes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `prompt_id` INTEGER NOT NULL,
                    `sort_order` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `code` TEXT NOT NULL,
                    FOREIGN KEY(`prompt_id`) REFERENCES `classification_prompts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX `index_classification_prompt_classes_prompt_id` ON `classification_prompt_classes` (`prompt_id`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_classification_prompt_classes_prompt_id_sort_order` ON `classification_prompt_classes` (`prompt_id`, `sort_order`)",
            )

            // Pre-existing v8 data:
            // 1) Classified CSV dataset (#100) with scores
            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`, `source_type`)
                VALUES (100, 'Classified CSV', 'classified.csv', 1700000010000, 'political', 'This text is about {}.', 'COMPLETED', 2, 1700000050000, NULL, 'CSV')
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`, `is_labeled`) VALUES (201, 100, 0, 'Parliament votes', 'political', 1)",
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`, `is_labeled`) VALUES (202, 100, 1, 'Pasta recipe', '', 1)",
            )
            db.execSQL(
                "INSERT INTO `evaluation_scores` (`id`, `dataset_id`, `unit_id`, `label`, `probability`, `scored_at_millis`) VALUES (301, 100, 201, 'political', 0.92, 1700000049000)",
            )
            db.execSQL(
                "INSERT INTO `evaluation_scores` (`id`, `dataset_id`, `unit_id`, `label`, `probability`, `scored_at_millis`) VALUES (302, 100, 202, 'political', 0.08, 1700000050000)",
            )

            // 2) Unclassified CSV dataset (#101) — should NOT get a dummy run
            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`, `source_type`)
                VALUES (101, 'Unclassified CSV', 'empty.csv', 1700000015000, 'political', 'This text is about {}.', 'NOT_CLASSIFIED', 0, NULL, NULL, 'CSV')
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO `evaluation_units` (`id`, `dataset_id`, `row_index`, `text`, `ground_truth_labels`, `is_labeled`) VALUES (203, 101, 0, 'Unscored row', 'political', 1)",
            )

            // 3) Classified Session-backed dataset (#102) with live Session & shared ground truth
            db.execSQL(
                "INSERT INTO `sessions` (`id`, `started_at_millis`, `ended_at_millis`) VALUES (1, 1700000000000, 1700000060000)",
            )
            db.execSQL(
                "INSERT INTO `content_units` (`id`, `session_id`, `content_type`, `text`, `author_handle`, `is_sponsored`, `captured_at_millis`) VALUES (10, 1, 'FEED_POST', 'Election debate', 'news', 0, 1700000010000)",
            )
            db.execSQL(
                "INSERT INTO `content_unit_ground_truth` (`content_unit_id`, `session_id`, `labels`, `labeled_at_millis`) VALUES (10, 1, 'political', 1700000020000)",
            )
            db.execSQL(
                """
                INSERT INTO `evaluation_datasets`
                (`id`, `name`, `source_file_name`, `imported_at_millis`, `candidate_labels`, `hypothesis_template`, `classification_status`, `classified_unit_count`, `classified_at_millis`, `last_error`, `source_type`)
                VALUES (102, 'Session Eval', NULL, 1700000025000, 'political', 'This text is about {}.', 'COMPLETED', 1, 1700000055000, NULL, 'SESSIONS')
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO `evaluation_dataset_sessions` (`dataset_id`, `session_id`, `added_at_millis`) VALUES (102, 1, 1700000025000)",
            )
            db.execSQL(
                "INSERT INTO `evaluation_content_unit_scores` (`id`, `dataset_id`, `content_unit_id`, `label`, `probability`, `scored_at_millis`) VALUES (401, 102, 10, 'political', 0.88, 1700000055000)",
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val evalRepo = EvaluationDatasetRepository(db.evaluationDatasetDao())
        val sessionRepo = SessionRepository(db.sessionDao())
        val contentUnitRepo = ContentUnitRepository(db.contentUnitDao())
        val gtRepo = GroundTruthRepository(db.contentUnitGroundTruthDao(), contentUnitRepo)
        val promptRepo = ClassificationPromptRepository(db.classificationPromptDao())

        // 1) Classified CSV dataset migrated into 1 initial ONNX Evaluation Run with scores intact
        val csvRuns = evalRepo.getRuns(100L)
        assertEquals(1, csvRuns.size)
        val csvRun = csvRuns.single()
        assertEquals(ClassifierBackendType.ONNX, csvRun.backendType)
        assertEquals(listOf("political"), csvRun.candidateLabels)
        assertEquals("This text is about {}.", csvRun.hypothesisTemplate)
        assertEquals(EvaluationClassificationStatus.COMPLETED, csvRun.status)
        assertEquals(2, csvRun.processedUnits)
        assertEquals(2, csvRun.totalUnits)
        assertEquals(1700000050000L, csvRun.completedAtMillis)

        val migratedCsvScores = evalRepo.getScoresForRun(csvRun.id)
        assertEquals(2, migratedCsvScores.size)
        assertEquals(0.92f, migratedCsvScores.first { it.unitId == 201L }.probability, 1e-4f)
        assertEquals(0.08f, migratedCsvScores.first { it.unitId == 202L }.probability, 1e-4f)

        // 2) Unclassified CSV dataset has 0 runs
        assertTrue(evalRepo.getRuns(101L).isEmpty())

        // 3) Classified Session-backed dataset migrated into 1 initial ONNX run while preserving ADR-0002 invariants
        val sessionRuns = evalRepo.getRuns(102L)
        assertEquals(1, sessionRuns.size)
        val sessionRun = sessionRuns.single()
        assertEquals(ClassifierBackendType.ONNX, sessionRun.backendType)
        assertEquals(1, sessionRun.processedUnits)
        assertEquals(1, sessionRun.totalUnits)
        val migratedSessionScores = evalRepo.getSessionDatasetScoresForRun(sessionRun.id)
        assertEquals(1, migratedSessionScores.size)
        assertEquals(0.88f, migratedSessionScores.single().probability, 1e-4f)
        assertEquals(listOf(1L), evalRepo.getDatasetSessionIds(102L))
        assertEquals(listOf("political"), gtRepo.getForSession(1L)[10L]?.labels)

        // 4) New LLM Evaluation Run can be added on top of migrated dataset without overwriting ONNX scores
        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Binary Pol",
                instructions = "Classify political posts.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        val llmRunId = evalRepo.createLlmRun(
            datasetId = 102L,
            modelName = "Qwen3-1.7B-Q4_K_M.gguf",
            prompt = prompt,
            totalUnits = 1,
        )
        evalRepo.recordRunSessionLlmPrediction(
            runId = llmRunId,
            datasetId = 102L,
            contentUnitId = 10L,
            predictedCode = "1",
            predictedLabel = "political",
            rawOutput = "1",
            parseStatus = LlmParseStatus.VALID,
            processedUnits = 1,
        )
        evalRepo.markRunCompleted(llmRunId, 102L, 1)

        assertEquals(2, evalRepo.getRuns(102L).size)
        assertEquals(1, evalRepo.getSessionLlmPredictionsForRun(llmRunId).size)
        assertEquals(1, evalRepo.getSessionDatasetScoresForRun(sessionRun.id).size)

        // Deleting Session-backed dataset cascades runs & predictions, preserves Session & shared ground truth
        evalRepo.deleteDataset(102L)
        assertTrue(evalRepo.getRuns(102L).isEmpty())
        assertTrue(evalRepo.getSessionLlmPredictionsForRun(llmRunId).isEmpty())
        assertTrue(evalRepo.getSessionDatasetScoresForRun(sessionRun.id).isEmpty())
        assertEquals(1, sessionRepo.getAllSessions().size)
        assertEquals(listOf("political"), gtRepo.getForSession(1L)[10L]?.labels)
    }

    @Test
    fun migratesFromVersion9To10PreservingOnnxSessionRunsAndSupportingLlmPredictions() = runTest {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a real v9 SQLite database by running v8 -> v9 schema setup directly.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 9")
            db.execSQL(
                """
                CREATE TABLE `sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `started_at_millis` INTEGER NOT NULL,
                    `ended_at_millis` INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `content_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `author_handle` TEXT,
                    `is_sponsored` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_content_units_session_id` ON `content_units` (`session_id`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_datasets` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `source_file_name` TEXT,
                    `imported_at_millis` INTEGER NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `classification_status` TEXT NOT NULL,
                    `classified_unit_count` INTEGER NOT NULL,
                    `classified_at_millis` INTEGER,
                    `last_error` TEXT,
                    `source_type` TEXT NOT NULL DEFAULT 'CSV'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `evaluation_units` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `row_index` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `ground_truth_labels` TEXT NOT NULL,
                    `is_labeled` INTEGER NOT NULL DEFAULT 1,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `backend_type` TEXT NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `candidate_labels` TEXT NOT NULL,
                    `hypothesis_template` TEXT,
                    `prompt_id` INTEGER,
                    `prompt_name` TEXT,
                    `prompt_instructions` TEXT,
                    `prompt_classes_encoded` TEXT NOT NULL,
                    `negative_class_label` TEXT,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_runs_dataset_id` ON `evaluation_runs` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_runs_dataset_id_created_at_millis` ON `evaluation_runs` (`dataset_id`, `created_at_millis`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `evaluation_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_scores_run_id` ON `evaluation_scores` (`run_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_scores_unit_id` ON `evaluation_scores` (`unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_evaluation_scores_run_id_unit_id_label` ON `evaluation_scores` (`run_id`, `unit_id`, `label`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_llm_predictions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `unit_id` INTEGER NOT NULL,
                    `predicted_code` TEXT,
                    `predicted_label` TEXT,
                    `raw_output` TEXT NOT NULL,
                    `parse_status` TEXT NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `evaluation_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `evaluation_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_llm_predictions_run_id` ON `evaluation_llm_predictions` (`run_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_llm_predictions_dataset_id` ON `evaluation_llm_predictions` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_llm_predictions_unit_id` ON `evaluation_llm_predictions` (`unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_evaluation_llm_predictions_run_id_unit_id` ON `evaluation_llm_predictions` (`run_id`, `unit_id`)")
            db.execSQL(
                """
                CREATE TABLE `session_classification_runs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `model_name` TEXT NOT NULL,
                    `hypothesis_template` TEXT NOT NULL,
                    `labels` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `processed_units` INTEGER NOT NULL,
                    `total_units` INTEGER NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `completed_at_millis` INTEGER,
                    `last_error` TEXT,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)")
            db.execSQL(
                """
                CREATE TABLE `content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)")
            db.execSQL("CREATE INDEX `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)")
            db.execSQL("CREATE INDEX `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)")
            db.execSQL(
                """
                CREATE TABLE `content_unit_ground_truth` (
                    `content_unit_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `labels` TEXT NOT NULL,
                    `labeled_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`content_unit_id`),
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_dataset_sessions` (
                    `dataset_id` INTEGER NOT NULL,
                    `session_id` INTEGER NOT NULL,
                    `added_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`dataset_id`, `session_id`),
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_dataset_sessions_dataset_id` ON `evaluation_dataset_sessions` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_dataset_sessions_session_id` ON `evaluation_dataset_sessions` (`session_id`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_content_unit_scores` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `probability` REAL NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `evaluation_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_scores_run_id` ON `evaluation_content_unit_scores` (`run_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_evaluation_content_unit_scores_run_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`run_id`, `content_unit_id`, `label`)")
            db.execSQL(
                """
                CREATE TABLE `evaluation_content_unit_llm_predictions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `run_id` INTEGER NOT NULL,
                    `dataset_id` INTEGER NOT NULL,
                    `content_unit_id` INTEGER NOT NULL,
                    `predicted_code` TEXT,
                    `predicted_label` TEXT,
                    `raw_output` TEXT NOT NULL,
                    `parse_status` TEXT NOT NULL,
                    `scored_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`run_id`) REFERENCES `evaluation_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`dataset_id`) REFERENCES `evaluation_datasets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_llm_predictions_run_id` ON `evaluation_content_unit_llm_predictions` (`run_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_llm_predictions_dataset_id` ON `evaluation_content_unit_llm_predictions` (`dataset_id`)")
            db.execSQL("CREATE INDEX `index_evaluation_content_unit_llm_predictions_content_unit_id` ON `evaluation_content_unit_llm_predictions` (`content_unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_evaluation_content_unit_llm_predictions_run_id_content_unit_id` ON `evaluation_content_unit_llm_predictions` (`run_id`, `content_unit_id`)")
            db.execSQL(
                """
                CREATE TABLE `classification_prompts` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `instructions` TEXT NOT NULL,
                    `negative_class_label` TEXT,
                    `created_at_millis` INTEGER NOT NULL,
                    `updated_at_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE `classification_prompt_classes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `prompt_id` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `code` TEXT NOT NULL,
                    `sort_order` INTEGER NOT NULL,
                    FOREIGN KEY(`prompt_id`) REFERENCES `classification_prompts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX `index_classification_prompt_classes_prompt_id` ON `classification_prompt_classes` (`prompt_id`)")
            db.execSQL("CREATE UNIQUE INDEX `index_classification_prompt_classes_prompt_id_sort_order` ON `classification_prompt_classes` (`prompt_id`, `sort_order`)")

            // Pre-existing v9 Session, Content Unit, and ONNX classification run + score
            db.execSQL(
                "INSERT INTO `sessions` (`id`, `started_at_millis`, `ended_at_millis`) VALUES (1, 1700000000000, 1700000060000)",
            )
            db.execSQL(
                "INSERT INTO `content_units` (`id`, `session_id`, `content_type`, `text`, `author_handle`, `is_sponsored`, `captured_at_millis`) VALUES (10, 1, 'FEED_POST', 'Parliament passes bill', 'news', 0, 1700000010000)",
            )
            db.execSQL(
                """
                INSERT INTO `session_classification_runs`
                (`id`, `session_id`, `model_name`, `hypothesis_template`, `labels`, `status`, `processed_units`, `total_units`, `created_at_millis`, `completed_at_millis`, `last_error`)
                VALUES (50, 1, 'mdeberta-v3.onnx', 'This text is about {}.', 'political', 'COMPLETED', 1, 1, 1700000020000, 1700000025000, NULL)
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO `content_unit_scores`
                (`id`, `run_id`, `session_id`, `content_unit_id`, `label`, `probability`, `scored_at_millis`)
                VALUES (500, 50, 1, 10, 'political', 0.91, 1700000025000)
                """.trimIndent(),
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val sessionClassificationRepo = SessionClassificationRepository(db.sessionClassificationDao())
        val promptRepo = ClassificationPromptRepository(db.classificationPromptDao())
        val sessionRepo = SessionRepository(db.sessionDao())

        // Existing v9 ONNX run preserved with default backendType = ONNX
        val legacyRun = sessionClassificationRepo.getRun(50L)
        assertNotNull(legacyRun)
        assertEquals(ClassifierBackendType.ONNX, legacyRun!!.backendType)
        assertEquals("mdeberta-v3.onnx", legacyRun.modelName)
        assertEquals(listOf("political"), legacyRun.labels)
        assertEquals(SessionClassificationStatus.COMPLETED, legacyRun.status)
        assertEquals(1, sessionClassificationRepo.getScoresForRun(50L).size)
        assertEquals(0.91f, sessionClassificationRepo.getScoresForRun(50L).single().probability, 1e-4f)

        // New Local LLM Session run with prompt snapshot + discrete predictions works
        val prompt = promptRepo.createPrompt(
            ClassificationPromptDraft(
                name = "Political Binary",
                instructions = "Classify political posts.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )
        val llmRunId = SessionRunStore(
            db.sessionClassificationDao(),
            ContentUnitRepository(db.contentUnitDao()),
        ).insertCompletedRun(
            targetId = 1L,
            configuration = ClassifierConfiguration.LocalLlm("Qwen3-1.7B-Q4_K_M.gguf", prompt),
            results = mapOf(10L to prediction("1", "political")),
        )

        val llmRun = sessionClassificationRepo.getRun(llmRunId)!!
        assertEquals(ClassifierBackendType.LOCAL_LLM, llmRun.backendType)
        assertEquals("Qwen3-1.7B-Q4_K_M.gguf", llmRun.modelName)
        assertEquals(prompt.id, llmRun.promptId)
        assertEquals("Political Binary", llmRun.promptName)
        assertEquals("Classify political posts.", llmRun.promptInstructions)
        assertEquals(prompt.classes, llmRun.promptClasses)
        assertEquals("non-political", llmRun.negativeClassLabel)

        val predictions = sessionClassificationRepo.getLlmPredictionsForRun(llmRunId)
        assertEquals(1, predictions.size)
        assertEquals("1", predictions.single().predictedCode)
        assertEquals("political", predictions.single().predictedLabel)
        assertEquals("1", predictions.single().rawOutput)
        assertEquals(LlmParseStatus.VALID, predictions.single().parseStatus)

        // Prior ONNX scores remain intact
        assertEquals(1, sessionClassificationRepo.getScoresForRun(50L).size)

        // Deleting Session cascades LLM runs and predictions cleanly
        sessionRepo.deleteSession(1L)
        assertTrue(sessionClassificationRepo.getLlmPredictionsForRun(llmRunId).isEmpty())
    }

    @Test
    fun migratesFromEveryEarlierVersionToTheCurrentOneKeepingAllData() = runTest {
        val latest = AppDatabase.ALL_MIGRATIONS.last().endVersion
        assertEquals((1 until latest).toList(), AppDatabase.ALL_MIGRATIONS.map { it.startVersion })

        for (version in 1 until latest) {
            val name = "from_v${version}_$dbName"
            createDatabaseWithDataAt(version, name)
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*AppDatabase.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            try {
                assertDataKept(version, db)
            } finally {
                db.close()
                context.deleteDatabase(name)
            }
        }
    }

    /**
     * Creates version 1 and upgrades it to [version] with the app's own migrations, adding rows to each
     * table in the version that introduced it. So the rows go through every later step.
     */
    private fun createDatabaseWithDataAt(version: Int, name: String) {
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE `sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`started_at_millis` INTEGER NOT NULL, `ended_at_millis` INTEGER)",
                )
                rowsAddedIn(1).forEach(db::execSQL)
                AppDatabase.ALL_MIGRATIONS.filter { it.endVersion <= version }.forEach { step ->
                    step.migrate(db)
                    rowsAddedIn(step.endVersion).forEach(db::execSQL)
                }
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build(),
        ).use { it.writableDatabase }
    }

    private fun rowsAddedIn(version: Int): List<String> = when (version) {
        1 -> listOf("INSERT INTO sessions (id, started_at_millis, ended_at_millis) VALUES (1, 100, 200)")
        2 -> listOf(
            "INSERT INTO content_units (id, session_id, content_type, text, author_handle, is_sponsored, " +
                "captured_at_millis) VALUES (10, 1, 'REEL', 'Election debate', 'news', 0, 150)",
        )
        3 -> listOf(
            "INSERT INTO evaluation_datasets (id, name, source_file_name, imported_at_millis, candidate_labels, " +
                "hypothesis_template, classification_status, classified_unit_count) " +
                "VALUES (100, 'CSV set', 'set.csv', 300, 'politics', 'About {}.', 'NOT_CLASSIFIED', 0)",
            "INSERT INTO evaluation_units (id, dataset_id, row_index, text, ground_truth_labels) " +
                "VALUES (200, 100, 0, 'CSV row', 'politics')",
        )
        9 -> listOf(
            "INSERT INTO evaluation_runs (id, dataset_id, backend_type, model_name, candidate_labels, " +
                "prompt_classes_encoded, status, processed_units, total_units, created_at_millis) " +
                "VALUES (300, 100, 'LOCAL_LLM', 'Qwen3.gguf', '', '', 'COMPLETED', 1, 1, 400)",
            "INSERT INTO evaluation_llm_predictions (id, run_id, dataset_id, unit_id, predicted_code, " +
                "predicted_label, raw_output, parse_status, scored_at_millis) " +
                "VALUES (400, 300, 100, 200, '1', 'political', ' 1', 'VALID', 500)",
            "INSERT INTO evaluation_content_unit_llm_predictions (id, run_id, dataset_id, content_unit_id, " +
                "predicted_code, predicted_label, raw_output, parse_status, scored_at_millis) " +
                "VALUES (500, 300, 100, 10, NULL, NULL, 'unsure', 'INVALID_OUTPUT', 600)",
        )
        10 -> listOf(
            "INSERT INTO session_classification_runs (id, session_id, model_name, hypothesis_template, labels, " +
                "status, processed_units, total_units, created_at_millis, backend_type) " +
                "VALUES (600, 1, 'Qwen3.gguf', '', 'political', 'COMPLETED', 1, 1, 700, 'LOCAL_LLM')",
            "INSERT INTO content_unit_llm_predictions (id, run_id, session_id, content_unit_id, predicted_code, " +
                "predicted_label, raw_output, parse_status, scored_at_millis) " +
                "VALUES (700, 600, 1, 10, '2', 'non-political', '2', 'VALID', 800)",
        )
        else -> emptyList()
    }

    private suspend fun assertDataKept(version: Int, db: AppDatabase) {
        val from = "from version $version"
        val evaluationRepository = EvaluationDatasetRepository(db.evaluationDatasetDao())
        val sessionRuns = SessionClassificationRepository(db.sessionClassificationDao())

        assertEquals(from, listOf(1L), SessionRepository(db.sessionDao()).getAllSessions().map { it.id })
        assertEquals(
            from,
            if (version >= 2) listOf("Election debate") else emptyList(),
            ContentUnitRepository(db.contentUnitDao()).getContentUnitsForSession(1L).map { it.text },
        )
        assertEquals(
            from,
            if (version >= 3) listOf("CSV row") else emptyList(),
            evaluationRepository.getUnits(100L).map { it.text },
        )
        assertEquals(
            from,
            if (version >= 9) {
                listOf(EvaluationLlmPrediction(400, 300, 100, 200, "1", "political", " 1", LlmParseStatus.VALID, 500))
            } else {
                emptyList()
            },
            evaluationRepository.getLlmPredictionsForRun(300L),
        )
        assertEquals(
            from,
            if (version >= 9) {
                listOf(
                    EvaluationLlmPrediction(500, 300, 100, 10, null, null, "unsure", LlmParseStatus.INVALID_OUTPUT, 600),
                )
            } else {
                emptyList()
            },
            evaluationRepository.getSessionLlmPredictionsForRun(300L),
        )
        assertEquals(
            from,
            if (version >= 10) {
                listOf(
                    ContentUnitLlmPrediction(700, 600, 1, 10, "2", "non-political", "2", LlmParseStatus.VALID, 800),
                )
            } else {
                emptyList()
            },
            sessionRuns.getLlmPredictionsForRun(600L),
        )
    }
}
