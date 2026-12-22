package com.screen.classifier.accessibility

import org.json.JSONArray
import org.json.JSONObject

object AccessibilitySnapshotSerializer {

    private const val KEY_CAPTURED_AT_MILLIS = "capturedAtMillis"
    private const val KEY_PACKAGE_NAME = "packageName"
    private const val KEY_EVENT_TYPE = "eventType"
    private const val KEY_EVENT_CLASS_NAME = "eventClassName"
    private const val KEY_ROOT = "root"

    private const val KEY_CLASS_NAME = "className"
    private const val KEY_VIEW_ID = "viewIdResourceName"
    private const val KEY_TEXT = "text"
    private const val KEY_CONTENT_DESCRIPTION = "contentDescription"
    private const val KEY_BOUNDS = "boundsInScreen"
    private const val KEY_LEFT = "left"
    private const val KEY_TOP = "top"
    private const val KEY_RIGHT = "right"
    private const val KEY_BOTTOM = "bottom"
    private const val KEY_VISIBLE = "isVisibleToUser"
    private const val KEY_CLICKABLE = "isClickable"
    private const val KEY_SCROLLABLE = "isScrollable"
    private const val KEY_CHECKABLE = "isCheckable"
    private const val KEY_CHECKED = "isChecked"
    private const val KEY_ENABLED = "isEnabled"
    private const val KEY_CHILDREN = "children"

    fun toJson(snapshot: AccessibilityTreeSnapshot, indentSpaces: Int = 2): String {
        val json = JSONObject().apply {
            put(KEY_CAPTURED_AT_MILLIS, snapshot.capturedAtMillis)
            put(KEY_PACKAGE_NAME, snapshot.packageName)
            put(KEY_EVENT_TYPE, snapshot.eventType)
            put(KEY_EVENT_CLASS_NAME, snapshot.eventClassName ?: JSONObject.NULL)
            put(KEY_ROOT, nodeToJson(snapshot.root))
        }
        return if (indentSpaces > 0) json.toString(indentSpaces) else json.toString()
    }

    fun fromJson(rawJson: String): AccessibilityTreeSnapshot {
        val json = JSONObject(rawJson)
        return AccessibilityTreeSnapshot(
            capturedAtMillis = json.getLong(KEY_CAPTURED_AT_MILLIS),
            packageName = json.getString(KEY_PACKAGE_NAME),
            eventType = json.getString(KEY_EVENT_TYPE),
            eventClassName = json.optNullableString(KEY_EVENT_CLASS_NAME),
            root = nodeFromJson(json.getJSONObject(KEY_ROOT)),
        )
    }

    private fun nodeToJson(node: AccessibilityNodeSnapshot): JSONObject {
        val boundsJson = JSONObject().apply {
            put(KEY_LEFT, node.boundsInScreen.left)
            put(KEY_TOP, node.boundsInScreen.top)
            put(KEY_RIGHT, node.boundsInScreen.right)
            put(KEY_BOTTOM, node.boundsInScreen.bottom)
        }
        val childrenArray = JSONArray().apply {
            for (child in node.children) {
                put(nodeToJson(child))
            }
        }
        return JSONObject().apply {
            put(KEY_CLASS_NAME, node.className ?: JSONObject.NULL)
            put(KEY_VIEW_ID, node.viewIdResourceName ?: JSONObject.NULL)
            put(KEY_TEXT, node.text ?: JSONObject.NULL)
            put(KEY_CONTENT_DESCRIPTION, node.contentDescription ?: JSONObject.NULL)
            put(KEY_BOUNDS, boundsJson)
            put(KEY_VISIBLE, node.isVisibleToUser)
            put(KEY_CLICKABLE, node.isClickable)
            put(KEY_SCROLLABLE, node.isScrollable)
            put(KEY_CHECKABLE, node.isCheckable)
            put(KEY_CHECKED, node.isChecked)
            put(KEY_ENABLED, node.isEnabled)
            put(KEY_CHILDREN, childrenArray)
        }
    }

    private fun nodeFromJson(json: JSONObject): AccessibilityNodeSnapshot {
        val boundsJson = json.getJSONObject(KEY_BOUNDS)
        val childrenArray = json.optJSONArray(KEY_CHILDREN)
        val children = if (childrenArray != null) {
            buildList(childrenArray.length()) {
                for (index in 0 until childrenArray.length()) {
                    add(nodeFromJson(childrenArray.getJSONObject(index)))
                }
            }
        } else {
            emptyList()
        }

        return AccessibilityNodeSnapshot(
            className = json.optNullableString(KEY_CLASS_NAME),
            viewIdResourceName = json.optNullableString(KEY_VIEW_ID),
            text = json.optNullableString(KEY_TEXT),
            contentDescription = json.optNullableString(KEY_CONTENT_DESCRIPTION),
            boundsInScreen = NodeBounds(
                left = boundsJson.getInt(KEY_LEFT),
                top = boundsJson.getInt(KEY_TOP),
                right = boundsJson.getInt(KEY_RIGHT),
                bottom = boundsJson.getInt(KEY_BOTTOM),
            ),
            isVisibleToUser = json.optBoolean(KEY_VISIBLE, false),
            isClickable = json.optBoolean(KEY_CLICKABLE, false),
            isScrollable = json.optBoolean(KEY_SCROLLABLE, false),
            isCheckable = json.optBoolean(KEY_CHECKABLE, false),
            isChecked = json.optBoolean(KEY_CHECKED, false),
            isEnabled = json.optBoolean(KEY_ENABLED, true),
            children = children,
        )
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return getString(key)
    }
}
