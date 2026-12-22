package com.screen.classifier.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.accessibility.AccessibilityEvent
import com.screen.classifier.ClassifierApplication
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

    private var screenOffReceiverRegistered = false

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
