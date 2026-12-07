package com.lockwallet.app

import com.lockwallet.app.update.AppUpdater
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 *  - Required official-certificate pin (L-62: no TOFU default).
 *  - Post-install verification on STATUS_SUCCESS (L-60: package + versionCode).
 *  - Update cancellation is a no-op when idle (L-61).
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
        val res = AppUpdater.verifyDownloadedApk(apk, sha, "com.lockwallet.app", 24L, certA, inspector, certA)
        assertTrue(res is AppUpdater.VerifyResult.Verified)
        assertEquals(25L, (res as AppUpdater.VerifyResult.Verified).archiveInfo.longVersionCode)
    }

    @Test fun verifyRejectsApkWhenArchiveCertDiffersFromOfficialPin() {
        // L-62: installed and archive certificates agree, but the archive key is not
        // the compiled-in official key — without the required pin this TOFU-sideloaded
        // install would have verified.
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("valid-apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())
        val res = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certA) },
            certB,
        )
        assertTrue(res is AppUpdater.VerifyResult.Rejected)
    }

    @Test fun verifyRejectsShaMismatchCertMismatchDowngradeAndWrongPackage() {
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())
        val badSha = "0".repeat(64)

        // 1) SHA-256 mismatch
        val rSha = AppUpdater.verifyDownloadedApk(
            apk, badSha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certA) },
            certA,
        )
        assertTrue(rSha is AppUpdater.VerifyResult.Rejected)

        // 2) Wrong signing certificate (attacker key)
        val rCert = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 25L, certB) },
            certA,
        )
        assertTrue(rCert is AppUpdater.VerifyResult.Rejected)

        // 3) Anti-downgrade (same or lower versionCode)
        val rSame = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 24L, certA) },
            certA,
        )
        assertTrue(rSame is AppUpdater.VerifyResult.Rejected)
        val rOlder = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 23L, certA) },
            certA,
        )
        assertTrue(rOlder is AppUpdater.VerifyResult.Rejected)

        // 4) Wrong package name
        val rPkg = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 24L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.evil.wallet", 25L, certA) },
            certA,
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
        // L-60: the installed package must match the session (package + versionCode).
        AppUpdater.installedInfoProvider = { AppUpdater.ApkArchiveInfo(app.packageName, 26L, certA) }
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

    // ------------------------------------------------------------------
    // M-33: TLS certificate (SPKI) pinning for the updater's GitHub hosts.
    // Fixtures are the real certificates captured from the live chains on
    // 2026-12-06 (leaf + intermediate + cross-signed root per host group),
    // plus a self-signed attacker certificate for the negative cases.
    // ------------------------------------------------------------------
    private fun certFromPem(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as X509Certificate

    private val sectigoE36Pem = """
-----BEGIN CERTIFICATE-----
MIIDXzCCAuagAwIBAgIQNuBZ7YiN1Xrt1XC2cn+b2jAKBggqhkjOPQQDAzBfMQsw
CQYDVQQGEwJHQjEYMBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQDEy1T
ZWN0aWdvIFB1YmxpYyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gUm9vdCBFNDYwHhcN
MjEwMzIyMDAwMDAwWhcNMzYwMzIxMjM1OTU5WjBgMQswCQYDVQQGEwJHQjEYMBYG
A1UEChMPU2VjdGlnbyBMaW1pdGVkMTcwNQYDVQQDEy5TZWN0aWdvIFB1YmxpYyBT
ZXJ2ZXIgQXV0aGVudGljYXRpb24gQ0EgRFYgRTM2MFkwEwYHKoZIzj0CAQYIKoZI
zj0DAQcDQgAEaKGnbAUnBYljHDmn/yUhxe3TLxKYuyzc9VXoSaCEV5F73Fhfa/Si
/RMsmwTFW3R9s7J6JpYZFmu4do3vk/Vgl6OCAYEwggF9MB8GA1UdIwQYMBaAFNEi
2kxZ8UtfJjiqndbu6w3D+6lhMB0GA1UdDgQWBBQXmagEwW/kLXCoChA9A9PpGrgm
YzAOBgNVHQ8BAf8EBAMCAYYwEgYDVR0TAQH/BAgwBgEB/wIBADAdBgNVHSUEFjAU
BggrBgEFBQcDAQYIKwYBBQUHAwIwGwYDVR0gBBQwEjAGBgRVHSAAMAgGBmeBDAEC
ATBUBgNVHR8ETTBLMEmgR6BFhkNodHRwOi8vY3JsLnNlY3RpZ28uY29tL1NlY3Rp
Z29QdWJsaWNTZXJ2ZXJBdXRoZW50aWNhdGlvblJvb3RFNDYuY3JsMIGEBggrBgEF
BQcBAQR4MHYwTwYIKwYBBQUHMAKGQ2h0dHA6Ly9jcnQuc2VjdGlnby5jb20vU2Vj
dGlnb1B1YmxpY1NlcnZlckF1dGhlbnRpY2F0aW9uUm9vdEU0Ni5wN2MwIwYIKwYB
BQUHMAGGF2h0dHA6Ly9vY3NwLnNlY3RpZ28uY29tMAoGCCqGSM49BAMDA2cAMGQC
MFsKnBQDh64l+v+aUYWjDCJKQMxHUUGmcwAYDIjJ9pbRYItMCIx5xu0oUb6sIfTX
qQIwPddcsDE4KdeLu1hJdpHgdLvsHAK3vygyLGujMU9xBJCDackRT93VHEE0gppg
NqdV
-----END CERTIFICATE-----
    """.trimIndent()

    private val sectigoE46Pem = """
-----BEGIN CERTIFICATE-----
MIIDRjCCAsugAwIBAgIQGp6v7G3o4ZtcGTFBto2Q3TAKBggqhkjOPQQDAzCBiDEL
MAkGA1UEBhMCVVMxEzARBgNVBAgTCk5ldyBKZXJzZXkxFDASBgNVBAcTC0plcnNl
eSBDaXR5MR4wHAYDVQQKExVUaGUgVVNFUlRSVVNUIE5ldHdvcmsxLjAsBgNVBAMT
JVVTRVJUcnVzdCBFQ0MgQ2VydGlmaWNhdGlvbiBBdXRob3JpdHkwHhcNMjEwMzIy
MDAwMDAwWhcNMzgwMTE4MjM1OTU5WjBfMQswCQYDVQQGEwJHQjEYMBYGA1UEChMP
U2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQDEy1TZWN0aWdvIFB1YmxpYyBTZXJ2ZXIg
QXV0aGVudGljYXRpb24gUm9vdCBFNDYwdjAQBgcqhkjOPQIBBgUrgQQAIgNiAAR2
+pmpbiDt+dd34wc7qNs9Xzjoq1WmVk/WSOrsfy2qw7LFeeyZYX8QeccCWvkEN/U0
NSt3zn8gj1KjAIns1aeibVvjS5KToID1AZTc8GgHHs3u/iVStSBDHBv+6xnOQ6Oj
ggEgMIIBHDAfBgNVHSMEGDAWgBQ64QmG1M8ZwpZ2dEl23OA1xmNjmjAdBgNVHQ4E
FgQU0SLaTFnxS18mOKqd1u7rDcP7qWEwDgYDVR0PAQH/BAQDAgGGMA8GA1UdEwEB
/wQFMAMBAf8wHQYDVR0lBBYwFAYIKwYBBQUHAwEGCCsGAQUFBwMCMBEGA1UdIAQK
MAgwBgYEVR0gADBQBgNVHR8ESTBHMEWgQ6BBhj9odHRwOi8vY3JsLnVzZXJ0cnVz
dC5jb20vVVNFUlRydXN0RUNDQ2VydGlmaWNhdGlvbkF1dGhvcml0eS5jcmwwNQYI
KwYBBQUHAQEEKTAnMCUGCCsGAQUFBzABhhlodHRwOi8vb2NzcC51c2VydHJ1c3Qu
Y29tMAoGCCqGSM49BAMDA2kAMGYCMQCMCyBit99vX2ba6xEkDe+YO7vC0twjbkv9
PKpqGGuZ61JZryjFsp+DFpEclCVy4noCMQCwvZDXD/m2Ko1HA5Bkmz7YQOFAiNDD
49IWa2wdT7R3DtODaSXH/BiXv8fwB9su4tU=
-----END CERTIFICATE-----
    """.trimIndent()

    private val leYr1Pem = """
-----BEGIN CERTIFICATE-----
MIIE2zCCAsOgAwIBAgIRAKICU/FfJpHAXcHOE7m8yk4wDQYJKoZIhvcNAQELBQAw
LjELMAkGA1UEBhMCVVMxDTALBgNVBAoTBElTUkcxEDAOBgNVBAMTB1Jvb3QgWVIw
HhcNMjUwOTAzMDAwMDAwWhcNMjgwOTAyMjM1OTU5WjAzMQswCQYDVQQGEwJVUzEW
MBQGA1UEChMNTGV0J3MgRW5jcnlwdDEMMAoGA1UEAxMDWVIxMIIBIjANBgkqhkiG
9w0BAQEFAAOCAQ8AMIIBCgKCAQEAoVi8X2xCYgMXvJxNPKp/oF13UMgmPABB07VC
LNDtoXmt9luEZNJSBV10VyT1Pz6LD8Zq1d2gc43WNl1AdRrj4sEnazbOiz0nPpmG
Bp2hui49oZtDIY6wdKeZAi5BbNU20CH6RSBBMLSQ9cXrH8dxdv4PAJ45ssGML68U
SE3BsjC2a6cAN9L5CgXVIQi5tfNiTPoFZZ3S0OlXqLmmtdV95udWAb5b6e/F49Di
CsH0Y00Ag72BVIb1hzynmKe+X0mERBTtsb3BwmpV9ipeBjMLoR/D9cHxHQCWoi5l
TmXwY015J5rGelz1nZjJuxc2kioaX29XJBnhMkP531rSdG5uMwIDAQABo4HuMIHr
MA4GA1UdDwEB/wQEAwIBhjATBgNVHSUEDDAKBggrBgEFBQcDATASBgNVHRMBAf8E
CDAGAQH/AgEAMB0GA1UdDgQWBBQfLzW+RhSCzUCxrnksVXj699Ro+zAfBgNVHSME
GDAWgBTe51tg0CJtQCh9Pw0B/qS1UrRRlDAyBggrBgEFBQcBAQQmMCQwIgYIKwYB
BQUHMAKGFmh0dHA6Ly95ci5pLmxlbmNyLm9yZy8wEwYDVR0gBAwwCjAIBgZngQwB
AgEwJwYDVR0fBCAwHjAcoBqgGIYWaHR0cDovL3lyLmMubGVuY3Iub3JnLzANBgkq
hkiG9w0BAQsFAAOCAgEA0+zvMq3kHig1ddTmmm+RibTr9/RpX7k4buanMMRqbV/y
IvP82zAHN3mvaw+cASuVsdpd0ikjhr4hnhJQLQOzOp2ccKrsdGOAgo0vddeISFAq
EWEV4lmUM3vFF796up+bSgmJ1u6RupDCMxDgF8M3eLvGuj6L0lu3zkQ0KuQLnKxL
tB0oQqn1Idg5CuuGpMvQzk29Pa3D/qHurc0EIM9SxukQuJqq63lxsYyRQFU8yMBO
hq1w5LbfaWNRrz1uklOfI/pYkAb2E2MTZrAMQkBIE2S8Jt1F8gRc96o/xOsrgvSk
a84AisX6xq1lz1Z7jGvrnXc4TMcjxZTjiTaihcYI1JIXZiLtEMSCa5l3cu8YWd6z
dLRQlqRdclVjuQfNHawRJ6GWlkK0QJosivTKwdBw3KxEtzGo8yMHERbsy57gP1UX
HOMcmZYQC0gtyR3SxfenIM/MxC3Ia2Ypab/kQ/CTnlIn2KQ5JUC6NYrGCbhFN9bp
5lKJStEwCUnLpntcrXk5XVDCNv/5RyWpRThkGOV7GetKkQ0qAY8hCzWK6oqnAhDZ
cjlYVdWfqOw3DIOX6EDNBgAqHarRVxyF9QZdOaXSyPJ0ueD2BYJEBgaCGQ8rAaU/
Qc123V5LTXDZW4CcsPBDyhy4v+c8hClAyw/IkJlfBqxB9D+/wvIMHgECZ4ptP6o=
-----END CERTIFICATE-----
    """.trimIndent()

    private val leRootYrPem = """
-----BEGIN CERTIFICATE-----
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
-----END CERTIFICATE-----
    """.trimIndent()

    private val apiLeafPem = """
-----BEGIN CERTIFICATE-----
MIID9DCCA5ugAwIBAgIQcxBbXhyNR9zFE9mSZZBh4TAKBggqhkjOPQQDAjBgMQsw
CQYDVQQGEwJHQjEYMBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTcwNQYDVQQDEy5T
ZWN0aWdvIFB1YmxpYyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gQ0EgRFYgRTM2MB4X
DTI2MTAyODAwMDAwMFoXDTI3MDEyNTIzNTk1OVowFzEVMBMGA1UEAwwMKi5naXRo
dWIuY29tMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE7TUu/xntlsqbuo3fCl5j
pydyrTHZDZGQSllJri0v9y5MnKIAECGAWfjt4Nuv2JOnsqefiwtvazzP7U6o+uLL
s6OCAn4wggJ6MB8GA1UdIwQYMBaAFBeZqATBb+QtcKgKED0D0+kauCZjMB0GA1Ud
DgQWBBRlhYjKcRGswhCq130Ghv3kJo2mHTAOBgNVHQ8BAf8EBAMCB4AwDAYDVR0T
AQH/BAIwADATBgNVHSUEDDAKBggrBgEFBQcDATBJBgNVHSAEQjBAMDQGCysGAQQB
sjEBAgIHMCUwIwYIKwYBBQUHAgEWF2h0dHBzOi8vc2VjdGlnby5jb20vQ1BTMAgG
BmeBDAECATCBhAYIKwYBBQUHAQEEeDB2ME8GCCsGAQUFBzAChkNodHRwOi8vY3J0
LnNlY3RpZ28uY29tL1NlY3RpZ29QdWJsaWNTZXJ2ZXJBdXRoZW50aWNhdGlvbkNB
RFZFMzYuY3J0MCMGCCsGAQUFBzABhhdodHRwOi8vb2NzcC5zZWN0aWdvLmNvbTAj
BgNVHREEHDAaggwqLmdpdGh1Yi5jb22CCmdpdGh1Yi5jb20wggEMBgorBgEEAdZ5
AgQCBIH9BIH6APgAdgDW1Y2p0BdT82pKoMdXSQKv68fcLNOM2fdkyAyJGR6fAgAA
AaF/7mRhAAAEAwBHMEUCIHXVMh4/FFCiZz7KfLbsF2rBsTqUQJtYd4obizq64kvE
AiEAhO/3XbSrLJgJS0EazDGDz10siLEATyAjZh3P/OMAV78AfgCigQAYc04Xbh1H
4JVA84G6VGaXzWOoQ1BxbrgJTtrxDQAAAaF/7mQ3AAgAAAUAMAgYMQQDAEcwRQIh
ALcSWyTfaxpe3AFydQnYZ1wj1tzZ1pOw9dMq8UWkF4aRAiBxviyUkKCAq6MQ4Lmu
LmutkVkb9dgDsGQmQ//rju4vZjAKBggqhkjOPQQDAgNHADBEAiBtZn1b7vw8lf/4
vx9bJBtIxrM0j58vkZ7VyXIQannOVAIgcuWHB6cVYm0KjwKaRy0LCF0Dg3XDkd05
WGePUNbSEuU=
-----END CERTIFICATE-----
    """.trimIndent()

    private val objLeafPem = """
-----BEGIN CERTIFICATE-----
MIIFRzCCBC+gAwIBAgISBqZeXTJ5ulZKTedOtdZEeNu4MA0GCSqGSIb3DQEBCwUA
MDMxCzAJBgNVBAYTAlVTMRYwFAYDVQQKEw1MZXQncyBFbmNyeXB0MQwwCgYDVQQD
EwNZUjEwHhcNMjYwOTMwMjM0NDQ2WhcNMjYxMjI5MjM0NDQ1WjAWMRQwEgYDVQQD
DAsqLmdpdGh1Yi5pbzCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAJ5v
cCX3iMOsvE/MS2wW4FhU49mznQlZk3JWoZZUvS7eBEJmS7WgL0GmZfRbYvpi6Jj3
tEu3XMsAwshw3VD3sGBVF715P9KBbzOcsprV+tHdBE6W0aIBeXh0br211DAAKLe6
wvUl8gsnNAX9w2REPbFRlS3OLKcHKTCoNe9vNA1H4wqvMZGCCxiSfWGV6aECYlCJ
7agyjfaMZDcgRmh9etkha1MuMdgqmhZyN4dK68pjXgiUlg1PWXGTfMnUmtpI6SKL
Cy/WTxn4EwEHp3RnuH2FoROqNaT/PSB9fgJRderXiLZCfAXUevdqHBd2QHBHPtXY
szda6avR4UI346zmU0kCAwEAAaOCAnAwggJsMA4GA1UdDwEB/wQEAwIFoDATBgNV
HSUEDDAKBggrBgEFBQcDATAMBgNVHRMBAf8EAjAAMB0GA1UdDgQWBBQkv28B7ZOO
2TtRvMz6OPOmEXTesDAfBgNVHSMEGDAWgBQfLzW+RhSCzUCxrnksVXj699Ro+zAz
BggrBgEFBQcBAQQnMCUwIwYIKwYBBQUHMAKGF2h0dHA6Ly95cjEuaS5sZW5jci5v
cmcvMGsGA1UdEQRkMGKCDCouZ2l0aHViLmNvbYILKi5naXRodWIuaW+CFyouZ2l0
aHVidXNlcmNvbnRlbnQuY29tggpnaXRodWIuY29tgglnaXRodWIuaW+CFWdpdGh1
YnVzZXJjb250ZW50LmNvbTATBgNVHSAEDDAKMAgGBmeBDAECATAuBgNVHR8EJzAl
MCOgIaAfhh1odHRwOi8veXIxLmMubGVuY3Iub3JnLzU3LmNybDCCAQ4GCisGAQQB
1nkCBAIEgf8EgfwA+gB3AMIxfldFGaNF7n843rKQQevHwiFaIr9/1bWtdprZDlLN
AAABoPTqY6sAAAQDAEgwRgIhAMkx3rfvs2Wbp+C7HuP66KjnAVOd0TBISqhlmG3i
XI2FAiEAuG5fbduLC6iNj0VA0Ff0Du0I7X5Ep3hCgCi3Y1ypbOkAfwCigQAYc04X
bh1H4JVA84G6VGaXzWOoQ1BxbrgJTtrxDQAAAaD06mcWAAgAAAUAGSPmdQQDAEgw
RgIhAI4wrGrWnEK0FZWenv0x8oYGsRwpBi8IYncGGUPR4ZWBAiEAtaGtzp9OCY1L
N0kvT44JFOS5QtmcaIl5gH1oZ8EJE/4wDQYJKoZIhvcNAQELBQADggEBADQyL2gT
QJZjQHdkPckmvH5qVpjxK4iQxo3VDY1cahEf8i0ADZwbFmSVY1QGUfLVMixcEtdi
rqik27F0dABcV4GVkJ5aBNO2SEwud5Hzqpr/Ehph/AqDOw3NUGGGQPPOmwK+M95s
1597qbGApjjIScgTjYZfxA+33JAj9zBm0frBnw9OZI3xrQ0h4GDuZmccfDkeFHVy
Vos/hNCc9Meim92ll7LdoHf3CvGu8VW7jAy+Rf7xtFD4qCTkObzcBi9b6vpsz3RB
m+oyGf/6lQ1YeU0gP07unocAryl3bfGtYTTLbOUg0MNiQ99Mv1Tl4Fuhx/6t/kUs
8As2fnldKCrZN8w=
-----END CERTIFICATE-----
    """.trimIndent()

    private val attackerPem = """
-----BEGIN CERTIFICATE-----
MIIDFzCCAf+gAwIBAgIUSKCk5O1k9PazRnnQacemP8P3FacwDQYJKoZIhvcNAQEL
BQAwGzEZMBcGA1UEAwwQYXR0YWNrZXIuZXhhbXBsZTAeFw0yNjEyMDYyMzM0MDZa
Fw0yNzEyMDYyMzM0MDZaMBsxGTAXBgNVBAMMEGF0dGFja2VyLmV4YW1wbGUwggEi
MA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQCaaRloDsKVxscxSQBHS4W1DC1K
rsryCn2tCmlesqreBMFLOHJBeXJIe9QZgh9w4ljmLFQxrVG4NOSZ+ZNaLoLaSTNt
5u4VtPgkgErInd5zTL6ujx27HKuf7l9wru7NkI/Ag/eFM7LDKplmBec+qvCedkVP
YCq7n8tg8tS3hEqDiNi+MrsDh2HUAEnTbW7CC++UFXGQTZ70SEW090q4mzZmVyq0
nnSStWv6usz1yNVuaIeNYp14Loo8rZp2DhMoqPfL7RQMjmTn8ITH/MKKIuUgEarw
RsS++79934ckkizdFLkqtVM7LGPQWH65pPlnQU5CsHkz0Dq8sCDFEPrGEBrHAgMB
AAGjUzBRMB0GA1UdDgQWBBT6V9BCPgHzq/n6QO8Idfr0Reyv+zAfBgNVHSMEGDAW
gBT6V9BCPgHzq/n6QO8Idfr0Reyv+zAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3
DQEBCwUAA4IBAQCCdwW9ZxtElK3F/XRurJi/HNTiw3JQAYNm4vVfXkK+DdwrSH7W
6y3TZC5r7Y4edRfk7s3L0QEQydUIg6jiessEHe4bEE/ieqNVISjlVIvfdSz63Lbo
NkbYT6x7YFNe1BZiS21N20LL0JwXprEB+obKQWcEw+UKWNEw69Gl3YqD1eZB8Xvz
QlmpRAWIuk2L8TyvpAzPoNDTg73Mdqpwz0Perh6E97KI9JqvnW/ABCqhdIWhC9cq
z+QU9W6bICY6d7n6d5KHA6aT/kHVCeKZQ+0hVhsreBWlvvQGqEnreoU5vzx8dq13
loVI6vBI8HKeMrzu1QVLWAbrgIQG5aXi1pzm
-----END CERTIFICATE-----
    """.trimIndent()

    @Test fun m33TlsPinsConfiguredForEveryAllowedHost() {
        for (host in AppUpdater.ALLOWED_HOSTS) {
            val pins = AppUpdater.pinsForHost(host)
            assertNotNull("no TLS pins configured for $host", pins)
            assertEquals("expected intermediate + root pins for $host", 2, pins!!.size)
            for (pin in pins) {
                assertEquals("pin must be base64 SHA-256 (44 chars)", 44, pin.length)
                assertTrue(pin.endsWith("="))
            }
        }
        assertNull(AppUpdater.pinsForHost("attacker.example"))
        assertNotNull(AppUpdater.pinsForHost("API.GITHUB.COM"))
    }

    @Test fun m33TlsSpkiPinMatchesRealGithubCaCerts() {
        // Real CA certificates from the live chains, 2026-12-06.
        assertEquals("ZSagvDzjltLkewXEBuDxIzpW/dpVw1Juvvmd0hhkzdY=", AppUpdater.spkiSha256Pin(certFromPem(sectigoE36Pem)))
        assertEquals("sLVjNUaFYfW7n6EtgBeEpjOlcnBdNPMrZDRF36iwBdE=", AppUpdater.spkiSha256Pin(certFromPem(sectigoE46Pem)))
        assertEquals("LoMHBotttiDko50Gi13uXW71eIy7LAttI+rYT8wXF4w=", AppUpdater.spkiSha256Pin(certFromPem(leYr1Pem)))
        assertEquals("fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88=", AppUpdater.spkiSha256Pin(certFromPem(leRootYrPem)))
        // Short-lived leaves (~90 days) must NOT be among the pins.
        val apiLeafPin = AppUpdater.spkiSha256Pin(certFromPem(apiLeafPem))
        assertNotNull(apiLeafPin)
        assertFalse(apiLeafPin!! in AppUpdater.pinsForHost("api.github.com")!!)
        val objLeafPin = AppUpdater.spkiSha256Pin(certFromPem(objLeafPem))
        assertNotNull(objLeafPin)
        assertFalse(objLeafPin!! in AppUpdater.pinsForHost("objects.githubusercontent.com")!!)
    }

    @Test fun m33TlsChainMatchingAcceptsRealChainsAndRejectsOthers() {
        val apiChain = arrayOf(certFromPem(apiLeafPem), certFromPem(sectigoE36Pem), certFromPem(sectigoE46Pem))
        val objChain = arrayOf(certFromPem(objLeafPem), certFromPem(leYr1Pem), certFromPem(leRootYrPem))
        val sectigoPins = AppUpdater.pinsForHost("api.github.com")!!
        val lePins = AppUpdater.pinsForHost("objects.githubusercontent.com")!!
        assertTrue(AppUpdater.chainMatchesPins(apiChain, sectigoPins))
        assertTrue(AppUpdater.chainMatchesPins(objChain, lePins))
        // Cross-host: a Sectigo chain must not satisfy the Let's Encrypt pins, and vice versa.
        assertFalse(AppUpdater.chainMatchesPins(apiChain, lePins))
        assertFalse(AppUpdater.chainMatchesPins(objChain, sectigoPins))
        // Attacker self-signed certificate matches neither pin set.
        val attackerChain = arrayOf(certFromPem(attackerPem))
        assertFalse(AppUpdater.chainMatchesPins(attackerChain, sectigoPins))
        assertFalse(AppUpdater.chainMatchesPins(attackerChain, lePins))
        // Intermediate-only and root-only chains still match (rotation tolerance).
        assertTrue(AppUpdater.chainMatchesPins(arrayOf(certFromPem(sectigoE36Pem)), sectigoPins))
        assertTrue(AppUpdater.chainMatchesPins(arrayOf(certFromPem(sectigoE46Pem)), sectigoPins))
        assertFalse(AppUpdater.chainMatchesPins(emptyArray<X509Certificate>(), sectigoPins))
    }

    @Test fun m33TlsPinnedSocketFactoryBuildsForEveryAllowedHost() {
        for (host in AppUpdater.ALLOWED_HOSTS) {
            val factory = AppUpdater.pinnedSocketFactoryFor(host)
            assertNotNull(factory)
            assertSame("factory must be cached per host", factory, AppUpdater.pinnedSocketFactoryFor(host))
        }
        assertTrue(runCatching { AppUpdater.pinnedSocketFactoryFor("attacker.example") }.isFailure)
    }

    @Test fun statusSuccessRejectsInstalledPackageMismatch() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        AppUpdater.clearSessionsForTest()

        // L-60: STATUS_SUCCESS for a session whose versionCode does not match the
        // actually installed package is rejected instead of reported as installed.
        AppUpdater.registerSessionForTest(sessionId = 78, token = "valid-token-128", versionCode = 26L, tagName = "v5.5.0")
        AppUpdater.installedInfoProvider = { AppUpdater.ApkArchiveInfo(app.packageName, 25L, certA) }
        val staleBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 78)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_PACKAGE_NAME, app.packageName)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertTrue(AppUpdater.handleInstallerBroadcast(app, staleBroadcast) is AppUpdater.BroadcastOutcome.Rejected)
        assertTrue(AppUpdater.phase is AppUpdater.Phase.Failed)

        // L-60: a matching installed package accepts the success.
        AppUpdater.registerSessionForTest(sessionId = 79, token = "valid-token-128", versionCode = 26L, tagName = "v5.5.0")
        AppUpdater.installedInfoProvider = { AppUpdater.ApkArchiveInfo(app.packageName, 26L, certA) }
        val okBroadcast = AppUpdater.buildStatusCallbackIntent(app, "valid-token-128")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, 79)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_PACKAGE_NAME, app.packageName)
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_SUCCESS)
        assertEquals(AppUpdater.BroadcastOutcome.Accepted, AppUpdater.handleInstallerBroadcast(app, okBroadcast))
        assertEquals(AppUpdater.Phase.Installed("v5.5.0", 26L), AppUpdater.phase)
        AppUpdater.clearSessionsForTest()
    }

    @Test fun cancelUpdateIsNoopWhenNothingIsRunning() {
        // L-61: cancelling with no in-flight update leaves the updater idle.
        AppUpdater.clearSessionsForTest()
        AppUpdater.cancelUpdate()
        assertEquals(AppUpdater.Phase.Idle, AppUpdater.phase)
        assertTrue(!AppUpdater.isBusyForTest)
        AppUpdater.clearSessionsForTest()
    }
}
