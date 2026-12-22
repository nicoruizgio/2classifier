package com.screen.classifier.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilitySnapshotMapperAndSerializerTest {

    @Test
    fun capturesInstagramNodeHierarchyIntoImmutableSnapshot() {
        val root = createNode(
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            className = "android.widget.FrameLayout",
            viewId = "com.instagram.android:id/layout_container_main",
            bounds = Rect(0, 0, 1080, 2400),
            scrollable = true,
        )
        val caption = createNode(
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            className = "android.widget.TextView",
            viewId = "com.instagram.android:id/row_feed_comment_textview_layout",
            text = "Breaking news on parliament vote #politics",
            contentDescription = "Post caption",
            bounds = Rect(32, 800, 1048, 960),
            clickable = true,
        )
        val likeButton = createNode(
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            className = "android.widget.ImageView",
            viewId = "com.instagram.android:id/row_feed_button_like",
            contentDescription = "Like",
            bounds = Rect(32, 970, 120, 1058),
            clickable = true,
            checkable = true,
            checked = true,
        )
        shadowOf(root).addChild(caption)
        shadowOf(root).addChild(likeButton)

        val snapshot = AccessibilitySnapshotMapper.captureSnapshot(
            rootNode = root,
            eventPackageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            eventClassName = "androidx.recyclerview.widget.RecyclerView",
            capturedAtMillis = 1_700_000_000_000L,
        )

        assertNotNull(snapshot)
        snapshot!!
        assertEquals(1_700_000_000_000L, snapshot.capturedAtMillis)
        assertEquals(PackageFilter.INSTAGRAM_PACKAGE_NAME, snapshot.packageName)
        assertEquals("TYPE_WINDOW_CONTENT_CHANGED", snapshot.eventType)
        assertEquals("androidx.recyclerview.widget.RecyclerView", snapshot.eventClassName)
        assertEquals("android.widget.FrameLayout", snapshot.root.className)
        assertEquals(NodeBounds(0, 0, 1080, 2400), snapshot.root.boundsInScreen)
        assertTrue(snapshot.root.isScrollable)
        assertEquals(2, snapshot.root.children.size)

        val capturedCaption = snapshot.root.children[0]
        assertEquals("Breaking news on parliament vote #politics", capturedCaption.text)
        assertEquals("Post caption", capturedCaption.contentDescription)
        assertEquals("com.instagram.android:id/row_feed_comment_textview_layout", capturedCaption.viewIdResourceName)
        assertTrue(capturedCaption.isClickable)

        val capturedLike = snapshot.root.children[1]
        assertNull(capturedLike.text)
        assertEquals("Like", capturedLike.contentDescription)
        assertTrue(capturedLike.isCheckable)
        assertTrue(capturedLike.isChecked)
    }

    @Test
    fun rejectsNonInstagramEventOrRootPackage() {
        val whatsappRoot = createNode(
            packageName = "com.whatsapp",
            className = "android.widget.FrameLayout",
            text = "Private message",
        )
        val instagramRoot = createNode(
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            className = "android.widget.FrameLayout",
            text = "Instagram caption",
        )

        assertNull(
            AccessibilitySnapshotMapper.captureSnapshot(
                rootNode = whatsappRoot,
                eventPackageName = "com.whatsapp",
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                eventClassName = null,
                capturedAtMillis = 1_000L,
            ),
        )
        // Defense-in-depth: even if event package claims Instagram, a non-Instagram root node is rejected.
        assertNull(
            AccessibilitySnapshotMapper.captureSnapshot(
                rootNode = whatsappRoot,
                eventPackageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                eventClassName = null,
                capturedAtMillis = 1_000L,
            ),
        )
        // Defense-in-depth: non-Instagram event package with Instagram root is also rejected.
        assertNull(
            AccessibilitySnapshotMapper.captureSnapshot(
                rootNode = instagramRoot,
                eventPackageName = "com.android.systemui",
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                eventClassName = null,
                capturedAtMillis = 1_000L,
            ),
        )
    }

    @Test
    fun serializerRoundTripsSnapshotLosslessly() {
        val original = AccessibilityTreeSnapshot(
            capturedAtMillis = 1_734_860_123_456L,
            packageName = PackageFilter.INSTAGRAM_PACKAGE_NAME,
            eventType = "TYPE_VIEW_SCROLLED",
            eventClassName = "androidx.recyclerview.widget.RecyclerView",
            root = AccessibilityNodeSnapshot(
                className = "android.widget.FrameLayout",
                viewIdResourceName = "com.instagram.android:id/root",
                text = null,
                contentDescription = null,
                boundsInScreen = NodeBounds(0, 0, 1080, 2400),
                isVisibleToUser = true,
                isClickable = false,
                isScrollable = true,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                children = listOf(
                    AccessibilityNodeSnapshot(
                        className = "android.widget.TextView",
                        viewIdResourceName = "com.instagram.android:id/caption",
                        text = "Debate sobre elecciones municipales… más",
                        contentDescription = "Caption",
                        boundsInScreen = NodeBounds(24, 500, 1056, 620),
                        isVisibleToUser = true,
                        isClickable = true,
                        isScrollable = false,
                        isCheckable = false,
                        isChecked = false,
                        isEnabled = true,
                        children = emptyList(),
                    ),
                ),
            ),
        )

        val json = AccessibilitySnapshotSerializer.toJson(original)
        val restored = AccessibilitySnapshotSerializer.fromJson(json)

        assertEquals(original, restored)
    }

    private fun createNode(
        packageName: String,
        className: String,
        viewId: String? = null,
        text: String? = null,
        contentDescription: String? = null,
        bounds: Rect = Rect(0, 0, 100, 100),
        visibleToUser: Boolean = true,
        clickable: Boolean = false,
        scrollable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        enabled: Boolean = true,
    ): AccessibilityNodeInfo {
        return AccessibilityNodeInfo.obtain().apply {
            this.packageName = packageName
            this.className = className
            this.viewIdResourceName = viewId
            this.text = text
            this.contentDescription = contentDescription
            @Suppress("DEPRECATION")
            setBoundsInScreen(bounds)
            this.isVisibleToUser = visibleToUser
            this.isClickable = clickable
            this.isScrollable = scrollable
            this.isCheckable = checkable
            this.isChecked = checked
            this.isEnabled = enabled
        }
    }
}
