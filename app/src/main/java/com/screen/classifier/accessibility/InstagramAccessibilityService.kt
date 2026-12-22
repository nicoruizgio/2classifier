package com.screen.classifier.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.accessibility.AccessibilityEvent
import com.screen.classifier.ClassifierApplication
import com.screen.classifier.inspector.AccessibilityInspectorRecorder
import com.screen.classifier.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class InstagramAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sessionCoordinator: SessionCoordinator
        get() = (application as ClassifierApplication).sessionCoordinator

    private val inspectorRecorder: AccessibilityInspectorRecorder
        get() = (application as ClassifierApplication).inspectorRecorder

    private var screenOffReceiverRegistered = false

    @Volatile
    private var lastContentCaptureMillis: Long = 0L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                serviceScope.launch {
                    sessionCoordinator.onScreenOff()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!screenOffReceiverRegistered) {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            screenOffReceiverRegistered = true
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val packageName = event.packageName
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            serviceScope.launch {
                sessionCoordinator.onWindowStateChanged(packageName)
            }
        }

        // Strictly ignore node hierarchies for all non-Instagram packages.
        if (!PackageFilter.shouldInspectNodeHierarchy(packageName)) {
            return
        }

        val nowMillis = System.currentTimeMillis()
        val shouldRecordInspector = inspectorRecorder.shouldCaptureNow()
        val shouldCaptureContent = shouldCaptureContentNow(event.eventType, nowMillis)
        if (!shouldRecordInspector && !shouldCaptureContent) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        val snapshot = AccessibilitySnapshotMapper.captureSnapshot(
            rootNode = rootNode,
            eventPackageName = packageName,
            eventType = event.eventType,
            eventClassName = event.className,
            capturedAtMillis = nowMillis,
        ) ?: return

        if (shouldCaptureContent) {
            lastContentCaptureMillis = nowMillis
            serviceScope.launch {
                sessionCoordinator.onInstagramSnapshot(snapshot)
            }
        }
        if (shouldRecordInspector) {
            serviceScope.launch {
                inspectorRecorder.recordSnapshot(snapshot)
            }
        }
    }

    private fun shouldCaptureContentNow(eventType: Int, nowMillis: Long): Boolean {
        val isRelevantEvent = eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!isRelevantEvent) return false
        return nowMillis - lastContentCaptureMillis >= CONTENT_CAPTURE_THROTTLE_MILLIS
    }

    companion object {
        private const val CONTENT_CAPTURE_THROTTLE_MILLIS = 350L
    }

    override fun onInterrupt() {
        serviceScope.launch {
            sessionCoordinator.onServiceDisconnected()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        runBlocking(Dispatchers.IO) {
            sessionCoordinator.onServiceDisconnected()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (screenOffReceiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            screenOffReceiverRegistered = false
        }
        runBlocking(Dispatchers.IO) {
            sessionCoordinator.onServiceDisconnected()
        }
        serviceScope.cancel()
        super.onDestroy()
    }
}
