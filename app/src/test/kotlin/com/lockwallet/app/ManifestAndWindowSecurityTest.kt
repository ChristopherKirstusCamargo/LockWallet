package com.lockwallet.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Robolectric checks of the merged manifest and window flags (spec §17.1: Robolectric proves
 * contracts, not hardware security). The release APK itself is inspected by `verifyReleaseApk`.
 */
@RunWith(AndroidJUnit4::class)
class ManifestAndWindowSecurityTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun backupIsDisabled() {
        val info = context.applicationInfo
        assertEquals("allowBackup must be false", 0, info.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test fun onlyAllowlistedPermissions() {
        val pkg = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkg.requestedPermissions?.toList().orEmpty()
            .filterNot { it.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") }.toSet()
        assertEquals(setOf("android.permission.USE_BIOMETRIC", "android.permission.HIDE_OVERLAY_WINDOWS",
            "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.INTERNET",
            "android.permission.CAMERA"), requested)
    }

    /** Internal version matches the build (never shown in the UI: final release is just "Lock Wallet"). */
    @Test fun aboutVersionMatchesTheBuild() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        assertEquals(info.versionName, BuildConfig.VERSION_NAME)
        assertEquals(33L, info.longVersionCode)
    }

    @Test fun signingAndPolicyChangesAlwaysRequirePin() {
        assertFalse(AuthPurpose.Sign("wallet").biometricAllowed())
        assertFalse(AuthPurpose.PrivacySign("wallet").biometricAllowed())
        assertFalse(AuthPurpose.LoosenPolicy(PolicyChange.Limit(0)).biometricAllowed())
        assertFalse(AuthPurpose.DeleteWallet("wallet").biometricAllowed())
        assertTrue(null.biometricAllowed())
    }

    @Test fun onlyTheLauncherIsExported() {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS
        val pkg = pm.getPackageInfo(context.packageName, flags)
        val exported = buildList {
            pkg.activities?.filter { it.exported }?.forEach { add(it.name) }
            pkg.receivers?.filter { it.exported }?.forEach { add(it.name) }
            pkg.services?.filter { it.exported }?.forEach { add(it.name) }
            pkg.providers?.filter { it.exported }?.forEach { add(it.name) }
        }
        assertEquals(listOf(MainActivity::class.java.name), exported)

        // R1 / R7: UpdateStatusReceiver must be declared in AndroidManifest.xml with android:exported="false".
        val updateReceiver = pkg.receivers?.firstOrNull {
            it.name == com.lockwallet.app.update.UpdateStatusReceiver::class.java.name
        }
        org.junit.Assert.assertNotNull("UpdateStatusReceiver missing from merged manifest", updateReceiver)
        assertFalse("UpdateStatusReceiver must never be exported", updateReceiver!!.exported)
    }

    @Test fun windowIsSecureAndFiltersObscuredTouches() {
        org.robolectric.Shadows.shadowOf(context).grantPermissions("android.permission.HIDE_OVERLAY_WINDOWS")
        MainActivity.rpcOverride = { null }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertTrue("FLAG_SECURE missing", flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertTrue(activity.window.decorView.filterTouchesWhenObscured)
            }
        }
    }

    @Test fun phraseScreensAreSensitiveToPartiallyObscuredTouches() {
        // L-22: ShowPhrase, Quiz and RestoreInput reveal the recovery phrase, exactly like Reveal/Export.
        assertTrue(sensitiveScreen(Screen.ShowPhrase))
        assertTrue(sensitiveScreen(Screen.Quiz))
        assertTrue(sensitiveScreen(Screen.RestoreInput(RestoreKind.PHRASE)))
        assertTrue(sensitiveScreen(Screen.Reveal("wallet")))
        assertTrue(sensitiveScreen(Screen.Export("wallet")))
        assertFalse(sensitiveScreen(Screen.Home))
    }
}
