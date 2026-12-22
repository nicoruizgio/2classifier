package com.screen.classifier.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.EvaluationDatasetSourceType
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
import java.io.File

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

        // Open through Room with MIGRATION_5_6, MIGRATION_6_7, and MIGRATION_7_8 (no destructive fallback)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8)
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
            .addMigrations(AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8)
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
            .addMigrations(AppDatabase.MIGRATION_7_8)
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
}
