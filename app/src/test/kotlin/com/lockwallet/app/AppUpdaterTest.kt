package com.lockwallet.app

import com.lockwallet.app.update.AppUpdater
import org.junit.Assert.assertEquals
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
}
