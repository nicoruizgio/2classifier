package com.screen.classifier

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Guards the on-device-only guarantee of ADR-0001 and ADR-0003. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MergedManifestPermissionsTest {

    @Test
    fun appNeverRequestsInternetPermissionEvenThroughLibraries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()

        // WorkManager contributes WAKE_LOCK, so its presence shows library manifests are included.
        assertTrue(
            "Expected the merged manifest, but found only $requested",
            Manifest.permission.WAKE_LOCK in requested,
        )
        assertFalse(
            "The app must not request INTERNET, but the merged manifest has $requested",
            Manifest.permission.INTERNET in requested,
        )
    }
}
