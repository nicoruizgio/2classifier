package com.screen.classifier.accessibility

import android.content.ComponentName
import com.screen.classifier.ui.SessionFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PackageFilterAndFormattersTest {

    @Test
    fun onlyInstagramPackageIsAllowedForNodeInspection() {
        assertTrue(PackageFilter.isInstagramPackage("com.instagram.android"))
        assertTrue(PackageFilter.shouldInspectNodeHierarchy("com.instagram.android"))

        assertFalse(PackageFilter.isInstagramPackage("com.instagram.android.debug"))
        assertFalse(PackageFilter.shouldInspectNodeHierarchy("com.whatsapp"))
        assertFalse(PackageFilter.shouldInspectNodeHierarchy("com.android.systemui"))
        assertFalse(PackageFilter.shouldInspectNodeHierarchy(null))
        assertFalse(PackageFilter.shouldInspectNodeHierarchy(""))
        assertFalse(PackageFilter.shouldInspectNodeHierarchy("   "))
        assertNull(PackageFilter.normalizePackageName("  "))
    }

    @Test
    fun accessibilityStatusCheckerMatchesFullAndShortComponentNames() {
        val component = ComponentName(
            "com.screen.classifier",
            "com.screen.classifier.accessibility.InstagramAccessibilityService",
        )

        assertTrue(
            AccessibilityStatusChecker.isComponentListed(
                "com.other/com.other.Svc:com.screen.classifier/com.screen.classifier.accessibility.InstagramAccessibilityService",
                component,
            ),
        )
        assertTrue(
            AccessibilityStatusChecker.isComponentListed(
                "com.screen.classifier/.accessibility.InstagramAccessibilityService",
                component,
            ),
        )
        assertFalse(
            AccessibilityStatusChecker.isComponentListed(
                "com.other/com.other.Svc",
                component,
            ),
        )
    }

    @Test
    fun sessionDurationFormatsClearly() {
        assertEquals("0s", SessionFormatters.formatDuration(0L))
        assertEquals("< 1s", SessionFormatters.formatDuration(450L))
        assertEquals("45s", SessionFormatters.formatDuration(45_000L))
        assertEquals("2m 5s", SessionFormatters.formatDuration(125_000L))
        assertEquals("1h 0m 3s", SessionFormatters.formatDuration(3_603_000L))
    }
}
