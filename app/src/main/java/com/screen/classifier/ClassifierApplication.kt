package com.screen.classifier

import android.app.Application
import android.content.Context
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.inspector.AccessibilityInspectorRecorder
import com.screen.classifier.inspector.InspectorDumpStore
import com.screen.classifier.session.SessionCoordinator

class ClassifierApplication : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var sessionRepository: SessionRepository
        private set

    lateinit var sessionCoordinator: SessionCoordinator
        private set

    lateinit var inspectorDumpStore: InspectorDumpStore
        private set

    lateinit var inspectorRecorder: AccessibilityInspectorRecorder
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.create(this)
        sessionRepository = SessionRepository(database.sessionDao())
        sessionCoordinator = SessionCoordinator(sessionRepository)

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
    }

    companion object {
        private const val PREFS_NAME = "classifier_prefs"
        private const val KEY_INSPECTOR_ENABLED = "accessibility_inspector_enabled"
    }
}
