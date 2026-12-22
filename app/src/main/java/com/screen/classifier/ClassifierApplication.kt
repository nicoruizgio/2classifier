package com.screen.classifier

import android.app.Application
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.session.SessionCoordinator

class ClassifierApplication : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var sessionRepository: SessionRepository
        private set

    lateinit var sessionCoordinator: SessionCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.create(this)
        sessionRepository = SessionRepository(database.sessionDao())
        sessionCoordinator = SessionCoordinator(sessionRepository)
    }
}
