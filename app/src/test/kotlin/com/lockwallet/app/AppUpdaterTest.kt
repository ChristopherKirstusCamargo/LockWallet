package com.lockwallet.app

import com.lockwallet.app.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/**
 * Security tests for [AppUpdater]:
 *  - URL & host pinning (HTTPS only, pinned GitHub hosts only, no userinfo/fragments/arbitrary ports).
 *  - Constant-time SHA-256 verification.
 *  - Signing certificate pinning (rejects APK signed with any other key).
 *  - Package-ID pinning and strict anti-downgrade check.
 */
@RunWith(RobolectricTestRunner::class)
class AppUpdaterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val certA = "cc8291e777d906af1181515735f7c7c5e4f2ce77b44e5e05810c118ac95f1009"
    private val certB = "1111111111111111111111111111111111111111111111111111111111111111"

    private fun sha256Hex(bytes: ByteArray): String =
        AppUpdater.bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun urlValidationPinsHttpsAndOfficialGitHubHostsOnly() {
        assertNotNull(AppUpdater.validateUpdateUrl("https://api.github.com/repos/ChristopherKirstusCamargo/LockWallet/releases/latest"))
        assertNotNull(AppUpdater.validateUpdateUrl("https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download/v5.3.0/LockWallet.apk"))
        assertNotNull(AppUpdater.validateUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertNotNull(AppUpdater.validateUpdateUrl("https://release-assets.githubusercontent.com/asset"))

        assertNull(AppUpdater.validateUpdateUrl("http://github.com/ChristopherKirstusCamargo/LockWallet/releases/latest"))
        assertNull(AppUpdater.validateUpdateUrl("https://evil.example/LockWallet.apk"))
        assertNull(AppUpdater.validateUpdateUrl("https://github.com.evil.com/LockWallet.apk"))
        assertNull(AppUpdater.validateUpdateUrl("https://user:pass@github.com/LockWallet.apk"))
        assertNull(AppUpdater.validateUpdateUrl("https://github.com:8443/LockWallet.apk"))
        assertNull(AppUpdater.validateUpdateUrl("https://127.0.0.1/LockWallet.apk"))
        assertNull(AppUpdater.validateUpdateUrl("file:///tmp/LockWallet.apk"))
    }

    @Test fun verifyAcceptsValidApkWithMatchingShaCertPackageAndNewerVersion() {
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("valid-apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())
        val inspector = AppUpdater.ArchiveInspector {
            AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certA)
        }
        val res = AppUpdater.verifyDownloadedApk(apk, sha, "com.lockwallet.app", 24L, certA, inspector)
        assertTrue(res is AppUpdater.VerifyResult.Verified)
        assertEquals(25L, (res as AppUpdater.VerifyResult.Verified).archiveInfo.longVersionCode)
    }

    @Test fun verifyRejectsShaMismatchCertMismatchDowngradeAndWrongPackage() {
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())
        val badSha = "0".repeat(64)

        // 1) SHA-256 mismatch
        val rSha = AppUpdater.verifyDownloadedApk(
            apk, badSha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certA) },
        )
        assertTrue(rSha is AppUpdater.VerifyResult.Rejected)

        // 2) Wrong signing certificate (attacker key)
        val rCert = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certB) },
        )
        assertTrue(rCert is AppUpdater.VerifyResult.Rejected)

        // 3) Anti-downgrade (same or lower versionCode)
        val rSame = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 24L, certA) },
        )
        assertTrue(rSame is AppUpdater.VerifyResult.Rejected)
        val rOlder = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 23L, certA) },
        )
        assertTrue(rOlder is AppUpdater.VerifyResult.Rejected)

        // 4) Wrong package name
        val rPkg = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.evil.wallet", 25L, certA) },
        )
        assertTrue(rPkg is AppUpdater.VerifyResult.Rejected)
    }

    @Test fun releaseJsonParsingRequiresBothOfficialAssetsAndPinnedUrls() {
        val validJson = """
            {
              "tag_name": "v5.4.0",
              "body": "Security update",
              "assets": [
                {"name": "LockWallet.apk", "browser_download_url": "https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download/v5.4.0/LockWallet.apk"},
                {"name": "LockWallet.apk.sha256", "browser_download_url": "https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download/v5.4.0/LockWallet.apk.sha256"}
              ]
            }
        """.trimIndent()
        val parsed = AppUpdater.parseReleaseJson(validJson)
        assertEquals("v5.4.0", parsed.tagName)
        assertEquals("a".repeat(64), AppUpdater.parseSha256File("  " + "A".repeat(64) + "  LockWallet.apk\n"))
        assertNull(AppUpdater.parseSha256File("not-a-sha"))

        val evilAssetUrlJson = validJson.replace("https://github.com/", "https://attacker.example/")
        val failed = runCatching { AppUpdater.parseReleaseJson(evilAssetUrlJson) }.isFailure
        assertTrue(failed)
    }

    /** LW2-06: strict tag, no duplicated assets, and the download path must be this repository and this tag. */
    @Test fun lw206ReleaseJsonRejectsMalformedTagDuplicatesAndForeignRepoPaths() {
        fun json(tag: String, apk: String, sha: String, extra: String = "") = """
            {"tag_name": "$tag", "assets": [
              {"name": "LockWallet.apk", "browser_download_url": "$apk"},
              {"name": "LockWallet.apk.sha256", "browser_download_url": "$sha"}$extra
            ]}
        """.trimIndent()
        val base = "https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download"
        fun ok(tag: String) = json(tag, "$base/$tag/LockWallet.apk", "$base/$tag/LockWallet.apk.sha256")
        assertEquals("v5.XIV", AppUpdater.parseReleaseJson(ok("v5.XIV")).tagName)
        assertEquals("v5.12.0", AppUpdater.parseReleaseJson(ok("v5.12.0")).tagName)
        for (bad in listOf("latest", "v5.XIIII", "5.XIV", "v5.xiv", "vXIV.0", "v5.14.0-beta")) {
            assertTrue(bad, runCatching { AppUpdater.parseReleaseJson(ok(bad)) }.isFailure)
        }
        val dup = json("v5.XIV", "$base/v5.XIV/LockWallet.apk", "$base/v5.XIV/LockWallet.apk.sha256",
            ",\n{\"name\": \"LockWallet.apk\", \"browser_download_url\": \"$base/v5.XIV/LockWallet.apk\"}")
        assertTrue(runCatching { AppUpdater.parseReleaseJson(dup) }.isFailure)
        val foreign = "https://github.com/someone/LockWallet/releases/download/v5.XIV"
        assertTrue(runCatching { AppUpdater.parseReleaseJson(json("v5.XIV", "$foreign/LockWallet.apk", "$base/v5.XIV/LockWallet.apk.sha256")) }.isFailure)
        assertTrue(runCatching { AppUpdater.parseReleaseJson(json("v5.XIV", "$base/v5.XIII/LockWallet.apk", "$base/v5.XIV/LockWallet.apk.sha256")) }.isFailure)
        assertTrue(runCatching { AppUpdater.parseReleaseJson(json("v5.XIV", "$base/v5.XIV/LockWallet.apk?x=1", "$base/v5.XIV/LockWallet.apk.sha256")) }.isFailure)
        assertTrue(AppUpdater.isOfficialAssetUrl("$base/v5.XIV/LockWallet.apk", "v5.XIV", "LockWallet.apk"))
        assertFalse(AppUpdater.isOfficialAssetUrl("$base/v5.XIV/../v5.XIII/LockWallet.apk", "v5.XIV", "LockWallet.apk"))
    }

    @Test fun r7StatusCallbackIntentUsesApplicationContextAndExplicitPrivateReceiver() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val wrapped = object : android.content.ContextWrapper(app) {}
        val callback = AppUpdater.buildStatusCallbackIntent(wrapped, "session-secret-token")

        assertEquals(AppUpdater.ACTION_UPDATE_STATUS, callback.action)
        assertEquals(app.packageName, callback.`package`)
        assertEquals(
            android.content.ComponentName(app.packageName, com.lockwallet.app.update.UpdateStatusReceiver::class.java.name),
            callback.component,
        )
        assertEquals("session-secret-token", callback.getStringExtra(AppUpdater.EXTRA_SESSION_TOKEN))
    }

    @Test fun r1ExportedMainActivityIgnoresForgedExternalUpdateStatusIntents() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        shadowApp.grantPermissions("android.permission.HIDE_OVERLAY_WINDOWS")
        shadowApp.clearNextStartedActivities()
        MainActivity.rpcOverride = { null }
        AppUpdater.clearSessionsForTest()

        val hijackPayload = android.content.Intent("com.attacker.HIJACK")
            .setData(android.net.Uri.parse("content://com.lockwallet.app/vault"))
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val forged = android.content.Intent(app, MainActivity::class.java)
            .setAction(AppUpdater.ACTION_UPDATE_STATUS)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(android.content.Intent.EXTRA_INTENT, hijackPayload)

        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, forged)
        try {
            controller.create().start().resume()
            assertNull("onCreate must never forward EXTRA_INTENT", shadowApp.nextStartedActivity)
            controller.newIntent(forged)
            assertNull("onNewIntent must never forward EXTRA_INTENT", shadowApp.nextStartedActivity)
            assertEquals(AppUpdater.Phase.Idle, AppUpdater.phase)
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test fun r1PrivateUpdateStatusReceiverEnforcesSessionTokenAndSanitizesConfirmationIntent() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        val shadowPm = org.robolectric.Shadows.shadowOf(app.packageManager)
        shadowApp.clearNextStartedActivities()
        AppUpdater.clearSessionsForTest()

        // Register a legitimate system PackageInstaller confirmation activity and an untrusted
        // third-party activity. The production sanitizer only consults
        // PackageManager.resolveActivity(intent, MATCH_SYSTEM_ONLY); Robolectric 4.18's
        // manifest-based component registration (installPackage/addIntentFilterForComponent)
        // does not make cross-app components resolvable for explicit intents, so we stub the
        // resolution outcome directly. Security semantics are preserved: the system activity
        // carries ApplicationInfo.FLAG_SYSTEM, the third-party one does not.
        fun installerResolveInfo(pkg: String, act: String, appFlags: Int) =
            android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply {
                    packageName = pkg
                    name = act
                    applicationInfo = android.content.pm.ApplicationInfo().apply {
                        packageName = pkg
                        flags = appFlags
                    }
                    exported = true
                    enabled = true
                }
            }
        val sysPkg = "com.android.packageinstaller"
        val sysAct = "$sysPkg.ConfirmInstallActivity"
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            android.content.Intent("android.content.pm.action.CONFIRM_INSTALL")
                .setComponent(android.content.ComponentName(sysPkg, sysAct)),
            installerResolveInfo(sysPkg, sysAct, android.content.pm.ApplicationInfo.FLAG_SYSTEM),
        )

        val evilPkg = "com.evil.spoofinstaller"
        val evilAct = "$evilPkg.FakeConfirmActivity"
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            android.content.Intent("com.evil.CONFIRM")
                .setComponent(android.content.ComponentName(evilPkg, evilAct)),
            installerResolveInfo(evilPkg, evilAct, 0), // Non-system app!
        )

        // 1) Unknown session ID or mismatched token is rejected before inspecting EXTRA_INTENT.
        AppUpdater.registerSessionForTest(sessionId = 77, token = "valid-token-128", versionCode = 26L, tagName = "v5.5.0")
        val wrongTokenBroadcast = AppUpdater.buildStatusCallbackIntent(app, "forged-token")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 77)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertTrue(AppUpdater.handleInstallerBroadcast(app, wrongTokenBroadcast) is AppUpdater.BroadcastOutcome.Rejected)

        val unknownSessionBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 999)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertTrue(AppUpdater.handleInstallerBroadcast(app, unknownSessionBroadcast) is AppUpdater.BroadcastOutcome.Rejected)

        val wrongPkgBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 77)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_PACKAGE_NAME, "com.other.pkg")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertTrue(AppUpdater.handleInstallerBroadcast(app, wrongPkgBroadcast) is AppUpdater.BroadcastOutcome.Rejected)

        // 2) Sanitizer blocks URI grant flags, ClipData, non-package/content schemes, and non-system activities.
        val validSystemConfirm = android.content.Intent("android.content.pm.action.CONFIRM_INSTALL")
            .setComponent(android.content.ComponentName(sysPkg, sysAct))
        assertNull(
            AppUpdater.sanitizeConfirmationIntent(
                app,
                android.content.Intent(validSystemConfirm).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        )
        assertNull(
            AppUpdater.sanitizeConfirmationIntent(
                app,
                android.content.Intent(validSystemConfirm).apply {
                    clipData = android.content.ClipData.newPlainText("leak", "secret")
                },
            )
        )
        assertNull(
            AppUpdater.sanitizeConfirmationIntent(
                app,
                android.content.Intent(validSystemConfirm).setData(android.net.Uri.parse("https://attacker.example/phish")),
            )
        )
        assertNull(
            AppUpdater.sanitizeConfirmationIntent(
                app,
                android.content.Intent("com.evil.CONFIRM").setComponent(android.content.ComponentName(evilPkg, evilAct)),
            )
        )

        // 3) Valid system confirmation intent is accepted, component-pinned, and transitions to AwaitingConfirmation.
        val pendingBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 77)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_PACKAGE_NAME, app.packageName)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(android.content.Intent.EXTRA_INTENT, validSystemConfirm)
        val outcome = AppUpdater.handleInstallerBroadcast(app, pendingBroadcast)
        assertTrue(outcome is AppUpdater.BroadcastOutcome.LaunchedConfirmation)
        val launched = shadowApp.nextStartedActivity
        assertNotNull(launched)
        assertEquals(android.content.ComponentName(sysPkg, sysAct), launched.component)
        assertTrue(AppUpdater.phase is AppUpdater.Phase.AwaitingConfirmation)

        // 4) Subsequent STATUS_SUCCESS with matching session token transitions cleanly to Installed and clears session.
        val successBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 77)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_PACKAGE_NAME, app.packageName)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertEquals(AppUpdater.BroadcastOutcome.Accepted, AppUpdater.handleInstallerBroadcast(app, successBroadcast))
        assertEquals(AppUpdater.Phase.Installed("v5.5.0", 26L), AppUpdater.phase)
        // Replaying the consumed session is rejected.
        assertTrue(AppUpdater.handleInstallerBroadcast(app, successBroadcast) is AppUpdater.BroadcastOutcome.Rejected)
        AppUpdater.clearSessionsForTest()
    }
}
