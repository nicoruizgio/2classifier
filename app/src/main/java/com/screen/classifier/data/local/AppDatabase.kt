package com.screen.classifier.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SessionEntity::class,
        ContentUnitEntity::class,
        EvaluationDatasetEntity::class,
        EvaluationUnitEntity::class,
        EvaluationRunEntity::class,
        EvaluationScoreEntity::class,
        EvaluationLlmPredictionEntity::class,
        SessionClassificationRunEntity::class,
        ContentUnitScoreEntity::class,
        ContentUnitLlmPredictionEntity::class,
        ContentUnitGroundTruthEntity::class,
        EvaluationDatasetSessionEntity::class,
        EvaluationContentUnitScoreEntity::class,
        EvaluationContentUnitLlmPredictionEntity::class,
        ClassificationPromptEntity::class,
        ClassificationPromptClassEntity::class,
    ],
    version = 11,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun sessionDao(): SessionDao

    abstract fun contentUnitDao(): ContentUnitDao

    abstract fun evaluationDatasetDao(): EvaluationDatasetDao

    abstract fun sessionClassificationDao(): SessionClassificationDao

    abstract fun contentUnitGroundTruthDao(): ContentUnitGroundTruthDao

    abstract fun classificationPromptDao(): ClassificationPromptDao

    companion object {
        private const val DATABASE_NAME = "instagram_classifier.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `content_units` (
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
                    "CREATE INDEX IF NOT EXISTS `index_content_units_session_id` ON `content_units` (`session_id`)",
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_datasets` (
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
                    CREATE TABLE IF NOT EXISTS `evaluation_units` (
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
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_units_dataset_id` ON `evaluation_units` (`dataset_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_scores` (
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
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_scores_unit_id_label` ON `evaluation_scores` (`unit_id`, `label`)",
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `session_classification_runs` (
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
                    "CREATE INDEX IF NOT EXISTS `index_session_classification_runs_session_id` ON `session_classification_runs` (`session_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `content_unit_scores` (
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
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_scores_run_id` ON `content_unit_scores` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_scores_session_id` ON `content_unit_scores` (`session_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_scores_content_unit_id` ON `content_unit_scores` (`content_unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_content_unit_scores_run_id_content_unit_id_label` ON `content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `content_unit_ground_truth` (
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
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_ground_truth_session_id` ON `content_unit_ground_truth` (`session_id`)",
                )
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `evaluation_datasets` ADD COLUMN `source_type` TEXT NOT NULL DEFAULT 'CSV'",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_dataset_sessions` (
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
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_dataset_sessions_dataset_id` ON `evaluation_dataset_sessions` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_dataset_sessions_session_id` ON `evaluation_dataset_sessions` (`session_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_content_unit_scores` (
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
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_dataset_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`dataset_id`, `content_unit_id`, `label`)",
                )
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `evaluation_units` ADD COLUMN `is_labeled` INTEGER NOT NULL DEFAULT 1",
                )
            }
        }

        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `classification_prompts` (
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
                    CREATE TABLE IF NOT EXISTS `classification_prompt_classes` (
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
                    "CREATE INDEX IF NOT EXISTS `index_classification_prompt_classes_prompt_id` ON `classification_prompt_classes` (`prompt_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_classification_prompt_classes_prompt_id_sort_order` ON `classification_prompt_classes` (`prompt_id`, `sort_order`)",
                )
            }
        }

        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_runs` (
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
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_runs_dataset_id` ON `evaluation_runs` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_runs_dataset_id_created_at_millis` ON `evaluation_runs` (`dataset_id`, `created_at_millis`)",
                )

                // Create an initial ONNX Evaluation Run for every previously classified or scored dataset.
                db.execSQL(
                    """
                    INSERT INTO `evaluation_runs` (
                        `dataset_id`,
                        `backend_type`,
                        `model_name`,
                        `candidate_labels`,
                        `hypothesis_template`,
                        `prompt_id`,
                        `prompt_name`,
                        `prompt_instructions`,
                        `prompt_classes_encoded`,
                        `negative_class_label`,
                        `status`,
                        `processed_units`,
                        `total_units`,
                        `created_at_millis`,
                        `completed_at_millis`,
                        `last_error`
                    )
                    SELECT
                        d.`id`,
                        'ONNX',
                        'ONNX',
                        d.`candidate_labels`,
                        d.`hypothesis_template`,
                        NULL,
                        NULL,
                        NULL,
                        '',
                        NULL,
                        d.`classification_status`,
                        d.`classified_unit_count`,
                        CASE
                            WHEN d.`source_type` = 'SESSIONS' THEN
                                (SELECT COUNT(*) FROM `content_units` cu
                                 INNER JOIN `evaluation_dataset_sessions` eds ON eds.`session_id` = cu.`session_id`
                                 WHERE eds.`dataset_id` = d.`id`)
                            ELSE
                                (SELECT COUNT(*) FROM `evaluation_units` u WHERE u.`dataset_id` = d.`id`)
                        END,
                        COALESCE(d.`classified_at_millis`, d.`imported_at_millis`),
                        d.`classified_at_millis`,
                        d.`last_error`
                    FROM `evaluation_datasets` d
                    WHERE d.`classification_status` != 'NOT_CLASSIFIED'
                       OR EXISTS (SELECT 1 FROM `evaluation_scores` s WHERE s.`dataset_id` = d.`id`)
                       OR EXISTS (SELECT 1 FROM `evaluation_content_unit_scores` cs WHERE cs.`dataset_id` = d.`id`)
                    """.trimIndent(),
                )

                // Rebuild evaluation_scores with run_id scoped to evaluation_runs.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_scores_new` (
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
                db.execSQL(
                    """
                    INSERT INTO `evaluation_scores_new` (`id`, `run_id`, `dataset_id`, `unit_id`, `label`, `probability`, `scored_at_millis`)
                    SELECT s.`id`, r.`id`, s.`dataset_id`, s.`unit_id`, s.`label`, s.`probability`, s.`scored_at_millis`
                    FROM `evaluation_scores` s
                    INNER JOIN `evaluation_runs` r ON r.`dataset_id` = s.`dataset_id`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `evaluation_scores`")
                db.execSQL("ALTER TABLE `evaluation_scores_new` RENAME TO `evaluation_scores`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_scores_run_id` ON `evaluation_scores` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_scores_dataset_id` ON `evaluation_scores` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_scores_unit_id` ON `evaluation_scores` (`unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_scores_run_id_unit_id_label` ON `evaluation_scores` (`run_id`, `unit_id`, `label`)",
                )

                // Rebuild evaluation_content_unit_scores with run_id scoped to evaluation_runs.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_content_unit_scores_new` (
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
                db.execSQL(
                    """
                    INSERT INTO `evaluation_content_unit_scores_new` (`id`, `run_id`, `dataset_id`, `content_unit_id`, `label`, `probability`, `scored_at_millis`)
                    SELECT cs.`id`, r.`id`, cs.`dataset_id`, cs.`content_unit_id`, cs.`label`, cs.`probability`, cs.`scored_at_millis`
                    FROM `evaluation_content_unit_scores` cs
                    INNER JOIN `evaluation_runs` r ON r.`dataset_id` = cs.`dataset_id`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `evaluation_content_unit_scores`")
                db.execSQL("ALTER TABLE `evaluation_content_unit_scores_new` RENAME TO `evaluation_content_unit_scores`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_run_id` ON `evaluation_content_unit_scores` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_dataset_id` ON `evaluation_content_unit_scores` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_content_unit_id` ON `evaluation_content_unit_scores` (`content_unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_content_unit_scores_run_id_content_unit_id_label` ON `evaluation_content_unit_scores` (`run_id`, `content_unit_id`, `label`)",
                )

                // Create discrete LLM prediction tables for CSV-backed and Session-backed Evaluation Datasets.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_llm_predictions` (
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
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_llm_predictions_run_id` ON `evaluation_llm_predictions` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_llm_predictions_dataset_id` ON `evaluation_llm_predictions` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_llm_predictions_unit_id` ON `evaluation_llm_predictions` (`unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_llm_predictions_run_id_unit_id` ON `evaluation_llm_predictions` (`run_id`, `unit_id`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evaluation_content_unit_llm_predictions` (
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
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_llm_predictions_run_id` ON `evaluation_content_unit_llm_predictions` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_llm_predictions_dataset_id` ON `evaluation_content_unit_llm_predictions` (`dataset_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_evaluation_content_unit_llm_predictions_content_unit_id` ON `evaluation_content_unit_llm_predictions` (`content_unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_evaluation_content_unit_llm_predictions_run_id_content_unit_id` ON `evaluation_content_unit_llm_predictions` (`run_id`, `content_unit_id`)",
                )
            }
        }

        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `backend_type` TEXT NOT NULL DEFAULT 'ONNX'",
                )
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `prompt_id` INTEGER",
                )
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `prompt_name` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `prompt_instructions` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `prompt_classes_encoded` TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE `session_classification_runs` ADD COLUMN `negative_class_label` TEXT",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `content_unit_llm_predictions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `run_id` INTEGER NOT NULL,
                        `session_id` INTEGER NOT NULL,
                        `content_unit_id` INTEGER NOT NULL,
                        `predicted_code` TEXT,
                        `predicted_label` TEXT,
                        `raw_output` TEXT NOT NULL,
                        `parse_status` TEXT NOT NULL,
                        `scored_at_millis` INTEGER NOT NULL,
                        FOREIGN KEY(`run_id`) REFERENCES `session_classification_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`session_id`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`content_unit_id`) REFERENCES `content_units`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_llm_predictions_run_id` ON `content_unit_llm_predictions` (`run_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_llm_predictions_session_id` ON `content_unit_llm_predictions` (`session_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_content_unit_llm_predictions_content_unit_id` ON `content_unit_llm_predictions` (`content_unit_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_content_unit_llm_predictions_run_id_content_unit_id` ON `content_unit_llm_predictions` (`run_id`, `content_unit_id`)",
                )
            }
        }

        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `content_unit_llm_predictions` ADD COLUMN `class_probabilities` TEXT")
                db.execSQL("ALTER TABLE `evaluation_llm_predictions` ADD COLUMN `class_probabilities` TEXT")
                db.execSQL("ALTER TABLE `evaluation_content_unit_llm_predictions` ADD COLUMN `class_probabilities` TEXT")
            }
        }

        /** Every upgrade step, oldest first. */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
        )

        fun create(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                DATABASE_NAME,
            )
                .addMigrations(*ALL_MIGRATIONS)
                .build()
        }
    }
}
