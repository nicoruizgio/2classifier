package com.screen.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards the on-device-only guarantee of ADR-0001 and ADR-0003 in every build variant.
 *
 * Reads the merged manifests themselves, whose paths app/build.gradle.kts passes in. Asking the
 * PackageManager would cover only the variant under test, on only the SDK version it runs as.
 */
class MergedManifestPermissionsTest {

    @Test
    fun noVariantRequestsInternetPermissionEvenThroughLibraries() {
        val manifests = System.getProperties().stringPropertyNames()
            .filter { it.startsWith(PROPERTY_PREFIX) }
            .associate { it.removePrefix(PROPERTY_PREFIX) to File(System.getProperty(it)) }
        assertTrue(
            "Expected the debug and release manifests, but got only ${manifests.keys}",
            manifests.keys.containsAll(listOf("debug", "release")),
        )

        manifests.forEach { (variant, manifest) ->
            val requested = requestedPermissions(manifest)
            // WorkManager contributes WAKE_LOCK, so its presence shows library manifests are included.
            assertTrue(
                "Expected the merged $variant manifest, but found only $requested",
                "android.permission.WAKE_LOCK" in requested.map { it.name },
            )
            assertEquals(
                "The app must not request INTERNET, but the merged $variant manifest does",
                emptyList<RequestedPermission>(),
                requested.filter { it.name == "android.permission.INTERNET" },
            )
        }
    }

    private data class RequestedPermission(val tag: String, val name: String, val maxSdkVersion: String)

    /** Includes `uses-permission-sdk-23`, and requests limited to some SDK versions. */
    private fun requestedPermissions(manifest: File): List<RequestedPermission> {
        val root = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest)
            .documentElement
        return (0 until root.childNodes.length)
            .mapNotNull { root.childNodes.item(it) as? Element }
            .filter { it.tagName.startsWith("uses-permission") }
            .map {
                RequestedPermission(
                    tag = it.tagName,
                    name = it.getAttributeNS(ANDROID_NAMESPACE, "name"),
                    maxSdkVersion = it.getAttributeNS(ANDROID_NAMESPACE, "maxSdkVersion"),
                )
            }
    }

    private companion object {
        const val PROPERTY_PREFIX = "mergedManifest."
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}
