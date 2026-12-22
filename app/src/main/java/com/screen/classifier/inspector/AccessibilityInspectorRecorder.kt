package com.screen.classifier.inspector

import com.screen.classifier.accessibility.AccessibilityTreeSnapshot
import com.screen.classifier.accessibility.PackageFilter
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AccessibilityInspectorRecorder(
    private val dumpStore: InspectorDumpStore,
    initialEnabled: Boolean = false,
    private val onEnabledChanged: (Boolean) -> Unit = {},
    private val clock: Clock = SystemClock,
    private val minDumpIntervalMillis: Long = DEFAULT_MIN_DUMP_INTERVAL_MILLIS,
) {
    private val lock = Any()
    private val _isEnabled = MutableStateFlow(initialEnabled)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    @Volatile
    private var lastDumpAtMillis: Long = Long.MIN_VALUE

    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (_isEnabled.value == enabled) return
            _isEnabled.value = enabled
            if (enabled) {
                lastDumpAtMillis = Long.MIN_VALUE
            }
        }
        onEnabledChanged(enabled)
    }

    fun shouldCaptureNow(): Boolean {
        if (!_isEnabled.value) return false
        val now = clock.nowMillis()
        val last = lastDumpAtMillis
        return last == Long.MIN_VALUE || (now - last) >= minDumpIntervalMillis
    }

    fun recordSnapshot(snapshot: AccessibilityTreeSnapshot?): InspectorDumpFile? {
        if (snapshot == null) return null
        if (!PackageFilter.shouldInspectNodeHierarchy(snapshot.packageName)) return null

        val shouldWrite = synchronized(lock) {
            if (!_isEnabled.value) return null
            val now = clock.nowMillis()
            val last = lastDumpAtMillis
            if (last != Long.MIN_VALUE && (now - last) < minDumpIntervalMillis) {
                return null
            }
            lastDumpAtMillis = now
            true
        }

        return if (shouldWrite) {
            dumpStore.saveSnapshot(snapshot)
        } else {
            null
        }
    }

    companion object {
        const val DEFAULT_MIN_DUMP_INTERVAL_MILLIS: Long = 500L
    }
}
