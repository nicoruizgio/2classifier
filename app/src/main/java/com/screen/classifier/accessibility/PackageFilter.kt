package com.screen.classifier.accessibility

object PackageFilter {
    const val INSTAGRAM_PACKAGE_NAME: String = "com.instagram.android"

    fun normalizePackageName(packageName: CharSequence?): String? {
        val value = packageName?.toString()?.trim()
        return if (value.isNullOrEmpty()) null else value
    }

    fun isInstagramPackage(packageName: CharSequence?): Boolean =
        normalizePackageName(packageName) == INSTAGRAM_PACKAGE_NAME

    /**
     * Strictly allows node-hierarchy inspection only for Instagram.
     * Non-Instagram packages are never inspected or captured.
     */
    fun shouldInspectNodeHierarchy(packageName: CharSequence?): Boolean =
        isInstagramPackage(packageName)
}
