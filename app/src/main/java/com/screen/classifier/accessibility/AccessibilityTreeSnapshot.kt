package com.screen.classifier.accessibility

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class AccessibilityNodeSnapshot(
    val className: String?,
    val viewIdResourceName: String?,
    val text: String?,
    val contentDescription: String?,
    val boundsInScreen: NodeBounds,
    val isVisibleToUser: Boolean,
    val isClickable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isEnabled: Boolean,
    val children: List<AccessibilityNodeSnapshot> = emptyList(),
)

data class AccessibilityTreeSnapshot(
    val capturedAtMillis: Long,
    val packageName: String,
    val eventType: String,
    val eventClassName: String?,
    val root: AccessibilityNodeSnapshot,
)
