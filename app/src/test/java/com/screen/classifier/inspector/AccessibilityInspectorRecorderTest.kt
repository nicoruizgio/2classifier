package com.screen.classifier.inspector

import com.screen.classifier.accessibility.AccessibilityNodeSnapshot
import com.screen.classifier.accessibility.AccessibilitySnapshotSerializer
import com.screen.classifier.accessibility.AccessibilityTreeSnapshot
import com.screen.classifier.accessibility.NodeBounds
import com.screen.classifier.accessibility.PackageFilter
import com.screen.classifier.domain.Clock
import com.screen.classifier.ui.SessionFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityInspectorRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun disabledInspectorNeverWritesFiles() {
        val store = InspectorDumpStore(tempFolder.newFolder("dumps"))
        val clock = FakeClock(1_000L)
        val recorder = AccessibilityInspectorRecorder(
            dumpStore = store,
            initialEnabled = false,
            clock = clock,
            minDumpIntervalMillis = 500L,
        )

        assertFalse(recorder.shouldCaptureNow())
        assertNull(recorder.recordSnapshot(sampleSnapshot(capturedAtMillis = 1_000L)))
        assertTrue(store.dumps.value.isEmpty())
    }

    @Test
    fun enabledInspectorDumpsInstagramSnapshotsAndIgnoresNonInstagramPackages() {
        val store = InspectorDumpStore(tempFolder.newFolder("dumps"))
        val clock = FakeClock(1_700_000_000_000L)
        var persistedToggle: Boolean? = null
        val recorder = AccessibilityInspectorRecorder(
            dumpStore = store,
            initialEnabled = false,
            onEnabledChanged = { persistedToggle = it },
            clock = clock,
            minDumpIntervalMillis = 500L,
        )

        recorder.setEnabled(true)
        assertEquals(true, persistedToggle)
        assertTrue(recorder.shouldCaptureNow())

        // Non-Instagram snapshots must NEVER be dumped even when Inspector mode is enabled.
        val whatsappSnapshot = sampleSnapshot(
            packageName = "com.whatsapp",
            capturedAtMillis = clock.nowMillis(),
            text = "Sensitive WhatsApp message",
        )
        assertNull(recorder.recordSnapshot(whatsappSnapshot))
        assertNull(store.saveSnapshot(whatsappSnapshot))
        assertTrue(store.dumps.value.isEmpty())

        // Valid Instagram snapshot is written as parseable JSON.
        val instagramSnapshot = sampleSnapshot(
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            capturedAtMillis = clock.nowMillis(),
            text = "Election policy thread",
        )
        val saved = recorder.recordSnapshot(instagramSnapshot)
        assertNotNull(saved)
        assertEquals(1, store.dumps.value.size)
        assertTrue(saved!!.name.endsWith(".json"))
        assertTrue(saved.sizeBytes > 0L)

        val deserialized = AccessibilitySnapshotSerializer.fromJson(saved.file.readText())
        assertEquals(instagramSnapshot, deserialized)

        // Within throttle window: skipped.
        clock.advanceBy(200L)
        assertFalse(recorder.shouldCaptureNow())
        assertNull(recorder.recordSnapshot(sampleSnapshot(capturedAtMillis = clock.nowMillis())))
        assertEquals(1, store.dumps.value.size)

        // Past throttle window: recorded and sorted newest first.
        clock.advanceBy(400L)
        assertTrue(recorder.shouldCaptureNow())
        val second = recorder.recordSnapshot(sampleSnapshot(capturedAtMillis = clock.nowMillis()))
        assertNotNull(second)
        assertEquals(2, store.dumps.value.size)
        assertEquals(second!!.name, store.dumps.value.first().name)
    }

    @Test
    fun deleteAndClearAllManageDumpFilesSafely() {
        val store = InspectorDumpStore(tempFolder.newFolder("dumps"))
        val first = store.saveSnapshot(sampleSnapshot(capturedAtMillis = 1_700_000_001_000L))!!
        val second = store.saveSnapshot(sampleSnapshot(capturedAtMillis = 1_700_000_002_000L))!!
        assertEquals(2, store.dumps.value.size)

        // Reject path traversal attempts.
        assertFalse(store.deleteDump("../outside.json"))
        assertNull(store.readDumpPreview("../outside.json"))

        // Single delete removes only the target dump.
        assertTrue(store.deleteDump(first.name))
        assertEquals(listOf(second.name), store.dumps.value.map { it.name })

        // Preview reads stored JSON.
        val preview = store.readDumpPreview(second.name)
        assertNotNull(preview)
        assertTrue(preview!!.contains("com.instagram.android"))

        // Clear all deletes remaining dumps.
        assertEquals(1, store.clearAllDumps())
        assertTrue(store.dumps.value.isEmpty())
    }

    @Test
    fun fileSizeFormatsReadableUnits() {
        assertEquals("0 B", SessionFormatters.formatFileSize(0L))
        assertEquals("512 B", SessionFormatters.formatFileSize(512L))
        assertEquals("1.5 KB", SessionFormatters.formatFileSize(1_536L))
        assertEquals("2.00 MB", SessionFormatters.formatFileSize(2L * 1_024L * 1_024L))
    }

    private fun sampleSnapshot(
        packageName: String = PackageFilter.INSTAGRAM_PACKAGE_NAME,
        capturedAtMillis: Long,
        text: String = "Sample caption",
    ): AccessibilityTreeSnapshot {
        return AccessibilityTreeSnapshot(
            capturedAtMillis = capturedAtMillis,
            packageName = packageName,
            eventType = "TYPE_WINDOW_CONTENT_CHANGED",
            eventClassName = "android.widget.FrameLayout",
            root = AccessibilityNodeSnapshot(
                className = "android.widget.FrameLayout",
                viewIdResourceName = "com.instagram.android:id/root",
                text = text,
                contentDescription = null,
                boundsInScreen = NodeBounds(0, 0, 1080, 2400),
                isVisibleToUser = true,
                isClickable = false,
                isScrollable = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
            ),
        )
    }

    private class FakeClock(private var currentMillis: Long) : Clock {
        override fun nowMillis(): Long = currentMillis
        fun advanceBy(deltaMillis: Long) {
            currentMillis += deltaMillis
        }
    }
}
