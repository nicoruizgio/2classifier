package com.screen.classifier

import android.app.Application
import android.content.Context
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmModelStore
import com.screen.classifier.classifier.LocalModelStore
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.GroundTruthRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.evaluation.WorkManagerEvaluationWorkScheduler
import com.screen.classifier.export.EvaluationCsvExporter
import com.screen.classifier.export.SessionCsvExporter
import com.screen.classifier.inspector.AccessibilityInspectorRecorder
import com.screen.classifier.inspector.InspectorDumpStore
import com.screen.classifier.session.SessionClassificationWorkScheduler
import com.screen.classifier.session.SessionCoordinator
import com.screen.classifier.session.WorkManagerSessionClassificationScheduler

class ClassifierApplication : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var sessionRepository: SessionRepository
        private set

    lateinit var contentUnitRepository: ContentUnitRepository
        private set

    lateinit var sessionClassificationRepository: SessionClassificationRepository
        private set

    lateinit var groundTruthRepository: GroundTruthRepository
        private set

    lateinit var sessionClassificationScheduler: SessionClassificationWorkScheduler
        private set

    lateinit var sessionCsvExporter: SessionCsvExporter
        private set

    lateinit var evaluationDatasetRepository: EvaluationDatasetRepository
        private set

    lateinit var evaluationCsvExporter: EvaluationCsvExporter
        private set

    lateinit var evaluationWorkScheduler: EvaluationWorkScheduler
        private set

    lateinit var sessionCoordinator: SessionCoordinator
        private set

    lateinit var inspectorDumpStore: InspectorDumpStore
        private set

    lateinit var inspectorRecorder: AccessibilityInspectorRecorder
        private set

    lateinit var localModelStore: LocalModelStore
        private set

    lateinit var classifierManager: ClassifierManager
        private set

    lateinit var localLlmModelStore: LocalLlmModelStore
        private set

    lateinit var localLlmManager: LocalLlmManager
        private set

    lateinit var classificationPromptRepository: ClassificationPromptRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.create(this)
        sessionRepository = SessionRepository(database.sessionDao())
        contentUnitRepository = ContentUnitRepository(database.contentUnitDao())
        sessionClassificationRepository = SessionClassificationRepository(database.sessionClassificationDao())
        groundTruthRepository = GroundTruthRepository(
            groundTruthDao = database.contentUnitGroundTruthDao(),
            contentUnitRepository = contentUnitRepository,
        )
        sessionClassificationScheduler = WorkManagerSessionClassificationScheduler(
            context = this,
            contentUnitRepository = contentUnitRepository,
            classificationRepository = sessionClassificationRepository,
        )
        sessionCsvExporter = SessionCsvExporter(
            contentUnitRepository = contentUnitRepository,
            classificationRepository = sessionClassificationRepository,
        )
        evaluationDatasetRepository = EvaluationDatasetRepository(database.evaluationDatasetDao())
        evaluationCsvExporter = EvaluationCsvExporter(evaluationDatasetRepository)
        evaluationWorkScheduler = WorkManagerEvaluationWorkScheduler(
            context = this,
            repository = evaluationDatasetRepository,
        )
        sessionCoordinator = SessionCoordinator(
            sessionRepository = sessionRepository,
            contentUnitRepository = contentUnitRepository,
        )

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val initialInspectorEnabled = prefs.getBoolean(KEY_INSPECTOR_ENABLED, false)

        inspectorDumpStore = InspectorDumpStore(InspectorDumpStore.defaultDirectory(this))
        inspectorRecorder = AccessibilityInspectorRecorder(
            dumpStore = inspectorDumpStore,
            initialEnabled = initialInspectorEnabled,
            onEnabledChanged = { enabled ->
                prefs.edit().putBoolean(KEY_INSPECTOR_ENABLED, enabled).apply()
            },
        )

        localModelStore = LocalModelStore(LocalModelStore.defaultDirectory(this))
        classifierManager = ClassifierManager(localModelStore)
        localLlmModelStore = LocalLlmModelStore(LocalLlmModelStore.defaultDirectory(this))
        localLlmManager = LocalLlmManager(localLlmModelStore)
        classificationPromptRepository = ClassificationPromptRepository(database.classificationPromptDao())
    }

    companion object {
        private const val PREFS_NAME = "classifier_prefs"
        private const val KEY_INSPECTOR_ENABLED = "accessibility_inspector_enabled"
    }
}
