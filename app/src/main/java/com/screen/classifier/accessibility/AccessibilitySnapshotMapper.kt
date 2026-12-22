package com.screen.classifier.accessibility

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Thin edge adapter that converts mutable Android [AccessibilityNodeInfo] hierarchies
 * into immutable [AccessibilityTreeSnapshot] trees while enforcing strict Instagram-only filtering.
 */
object AccessibilitySnapshotMapper {

    const val DEFAULT_MAX_DEPTH: Int = 64

    fun captureSnapshot(
        rootNode: AccessibilityNodeInfo?,
        eventPackageName: CharSequence?,
        eventType: Int,
        eventClassName: CharSequence?,
        capturedAtMillis: Long,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): AccessibilityTreeSnapshot? {
        if (rootNode == null) return null

        val normalizedEventPackage = PackageFilter.normalizePackageName(eventPackageName)
        if (!PackageFilter.shouldInspectNodeHierarchy(normalizedEventPackage)) {
            return null
        }

        val normalizedRootPackage = PackageFilter.normalizePackageName(rootNode.packageName)
        if (!PackageFilter.shouldInspectNodeHierarchy(normalizedRootPackage)) {
            return null
        }

        val rootSnapshot = mapNode(rootNode, depth = 0, maxDepth = maxDepth)
        return AccessibilityTreeSnapshot(
            capturedAtMillis = capturedAtMillis,
            packageName = normalizedRootPackage!!,
            eventType = AccessibilityEvent.eventTypeToString(eventType),
            eventClassName = eventClassName?.toString()?.takeIf { it.isNotBlank() },
            root = rootSnapshot,
        )
    }

    private fun mapNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        maxDepth: Int,
    ): AccessibilityNodeSnapshot {
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val children = if (depth < maxDepth && node.childCount > 0) {
            buildList(node.childCount) {
                for (index in 0 until node.childCount) {
                    val child = node.getChild(index) ?: continue
                    try {
                        add(mapNode(child, depth = depth + 1, maxDepth = maxDepth))
                    } finally {
                        recycleIfNeeded(child)
                    }
                }
            }
        } else {
            emptyList()
        }

        return AccessibilityNodeSnapshot(
            className = node.className?.toString(),
            viewIdResourceName = node.viewIdResourceName,
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            boundsInScreen = NodeBounds(
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom,
            ),
            isVisibleToUser = node.isVisibleToUser,
            isClickable = node.isClickable,
            isScrollable = node.isScrollable,
            isCheckable = node.isCheckable,
            isChecked = node.isChecked,
            isEnabled = node.isEnabled,
            children = children,
        )
    }

    @Suppress("DEPRECATION")
    private fun recycleIfNeeded(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                node.recycle()
            } catch (_: IllegalStateException) {
                // Ignore if already recycled by the framework or test harness.
            }
        }
    }
}
