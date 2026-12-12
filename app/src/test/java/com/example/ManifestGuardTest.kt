package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Guards the core privacy promise: CleanDraft has no way to talk to the
 * network, so documents can never leave the device. This was originally
 * buried in a template-named test class; it is kept as a deliberate,
 * first-class regression guard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ManifestGuardTest {

    @Test
    fun `manifest requests zero network permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = info.requestedPermissions.orEmpty().toSet()
        assertFalse(
            "INTERNET permission must never be requested",
            requested.contains(Manifest.permission.INTERNET)
        )
        assertFalse(
            "ACCESS_NETWORK_STATE permission must never be requested",
            requested.contains(Manifest.permission.ACCESS_NETWORK_STATE)
        )
    }
}
