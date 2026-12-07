package com.lockwallet.app

import com.lockwallet.app.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.MessageDigest

/**
 * Regression tests for audit finding M-34 (AppUpdater: no tag↔asset↔versionCode binding;
 * unparseable tag offered as an update):
 *
 *  - An unparseable tag is never "newer" (`isNewerTag` returns null) and the
 *    `checkInBackground` gate (`!= true`) treats null as "not an update", never `Available`.
 *  - `parseReleaseJson` rejects draft/prerelease flags (defense in depth: `/releases/latest`
 *    already excludes them server-side, per the audit's partial refutation), rejects
 *    unparseable tags, and requires asset URLs to be exactly the canonical
 *    `releases/download/<tag>/<asset>` URLs of this repo.
 *  - `validateKnownRelease` revalidates a cached release before any download in
 *    `startBackgroundUpdate`.
 *  - `verifyDownloadedApk` binds the downloaded APK's manifest `versionName` to the
 *    release tag, so an official APK of a different version cannot be served under a
 *    newer tag.
 */
@RunWith(RobolectricTestRunner::class)
class AppUpdaterM34Test {
    @get:Rule val tmp = TemporaryFolder()

    private val certA = "cc8291e777d906af1181515735f7c7c5e4f2ce77b44e5e05810c118ac95f1009"

    private fun sha256Hex(bytes: ByteArray): String =
        AppUpdater.bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun releaseJson(
        tag: String,
        apkUrl: String,
        shaUrl: String,
        extra: String = "",
    ): String = """
        {
          "tag_name": "$tag",
          "body": "Update",
          $extra
          "assets": [
            {"name": "LockWallet.apk", "browser_download_url": "$apkUrl"},
            {"name": "LockWallet.apk.sha256", "browser_download_url": "$shaUrl"}
          ]
        }
    """.trimIndent()

    private fun canonical(tag: String, asset: String): String =
        "https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download/$tag/$asset"

    // --- isNewerTag: unparseable tag is never "newer" (the M-34 offer condition) ---

    @Test fun unparseableTagIsNeverNewer() {
        // The pre-fix bug: isNewerTag returned null and checkInBackground treated
        // `null == false` as false, so any of these tags was offered as Phase.Available.
        // The fixed gate offers Available only when isNewerTag(...) == true; null (or
        // false) yields UpToDate instead.
        val unparseable = listOf(
            "v5.13.0-rc1",
            "v5.13.0+build.7",
            "release-candidate",
            "v5.13-beta",
            "latest",
            "",
            "v",
            "5.13.0.0.1",
        )
        for (tag in unparseable) {
            assertNull("tag '$tag' must not parse", AppUpdater.isNewerTag(tag, "5.12.0"))
            assertTrue(
                "unparseable tag '$tag' must be treated as not-newer by the offer gate",
                AppUpdater.isNewerTag(tag, "5.12.0") != true,
            )
        }
        // Normal comparisons are unchanged.
        assertEquals(true, AppUpdater.isNewerTag("v5.13.0", "5.12.0"))
        assertEquals(false, AppUpdater.isNewerTag("v5.12.0", "5.12.0"))
        assertEquals(false, AppUpdater.isNewerTag("v5.11.0", "5.12.0"))
        assertEquals(true, AppUpdater.isNewerTag("5.13", "5.12.0"))
    }

    @Test fun versionNameFromTagNormalizesTag() {
        assertEquals("5.13.0", AppUpdater.versionNameFromTag("v5.13.0"))
        assertEquals("5.13.0", AppUpdater.versionNameFromTag("5.13.0"))
        assertEquals("5.13", AppUpdater.versionNameFromTag("v5.13"))
        assertNull(AppUpdater.versionNameFromTag("v5.13.0-rc1"))
    }

    // --- parseReleaseJson: draft / prerelease / unparseable tag / unbound asset URL ---

    @Test fun parseReleaseJsonAcceptsWellFormedCanonicalRelease() {
        val parsed = AppUpdater.parseReleaseJson(
            releaseJson("v5.13.0", canonical("v5.13.0", "LockWallet.apk"), canonical("v5.13.0", "LockWallet.apk.sha256")),
        )
        assertEquals("v5.13.0", parsed.tagName)
        assertEquals(canonical("v5.13.0", "LockWallet.apk"), parsed.apkUrl)
    }

    @Test fun parseReleaseJsonRejectsDraftAndPrerelease() {
        // Partial refutation in the audit: /releases/latest excludes these server-side,
        // but the code must not rely on the server alone (defense in depth).
        val draft = releaseJson(
            "v5.13.0",
            canonical("v5.13.0", "LockWallet.apk"),
            canonical("v5.13.0", "LockWallet.apk.sha256"),
            extra = "\"draft\": true,",
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(draft) }.isFailure)

        val prerelease = releaseJson(
            "v5.13.0",
            canonical("v5.13.0", "LockWallet.apk"),
            canonical("v5.13.0", "LockWallet.apk.sha256"),
            extra = "\"prerelease\": true,",
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(prerelease) }.isFailure)
    }

    @Test fun parseReleaseJsonRejectsUnparseableTag() {
        val json = releaseJson(
            "v5.13.0-rc1",
            canonical("v5.13.0-rc1", "LockWallet.apk"),
            canonical("v5.13.0-rc1", "LockWallet.apk.sha256"),
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(json) }.isFailure)
    }

    @Test fun parseReleaseJsonRejectsAssetUrlNotBoundToTagOrRepo() {
        // Asset URL pointing at another tag's artifact under this release's tag.
        val wrongTag = releaseJson(
            "v5.13.0",
            canonical("v5.12.0", "LockWallet.apk"),
            canonical("v5.13.0", "LockWallet.apk.sha256"),
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(wrongTag) }.isFailure)

        // Asset URL from another repo.
        val wrongRepo = releaseJson(
            "v5.13.0",
            "https://github.com/attacker/EvilWallet/releases/download/v5.13.0/LockWallet.apk",
            canonical("v5.13.0", "LockWallet.apk.sha256"),
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(wrongRepo) }.isFailure)

        // Canonical path with an appended query string is not the canonical URL.
        val withQuery = releaseJson(
            "v5.13.0",
            canonical("v5.13.0", "LockWallet.apk") + "?x=1",
            canonical("v5.13.0", "LockWallet.apk.sha256"),
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(withQuery) }.isFailure)

        // .sha256 URL bound to a different tag.
        val wrongShaTag = releaseJson(
            "v5.13.0",
            canonical("v5.13.0", "LockWallet.apk"),
            canonical("v5.12.0", "LockWallet.apk.sha256"),
        )
        assertTrue(runCatching { AppUpdater.parseReleaseJson(wrongShaTag) }.isFailure)
    }

    // --- validateKnownRelease: revalidation before download in startBackgroundUpdate ---

    private fun knownRelease(
        tag: String = "v5.13.0",
        apkUrl: String = canonical("v5.13.0", "LockWallet.apk"),
        shaUrl: String = canonical("v5.13.0", "LockWallet.apk.sha256"),
    ) = AppUpdater.ReleaseInfo(tag, apkUrl, shaUrl, "a".repeat(64), "")

    @Test fun validateKnownReleaseAcceptsStrictlyNewerBoundRelease() {
        assertNull(AppUpdater.validateKnownRelease(knownRelease(), "5.12.0"))
    }

    @Test fun validateKnownReleaseRejectsSameOlderOrUnparseableTag() {
        assertNotNull(AppUpdater.validateKnownRelease(knownRelease(tag = "v5.12.0"), "5.12.0"))
        assertNotNull(AppUpdater.validateKnownRelease(knownRelease(tag = "v5.11.0"), "5.12.0"))
        assertNotNull(AppUpdater.validateKnownRelease(knownRelease(tag = "v5.13.0-rc1"), "5.12.0"))
        assertNotNull(AppUpdater.validateKnownRelease(knownRelease(tag = "latest"), "5.12.0"))
    }

    @Test fun validateKnownReleaseRejectsUnboundAssetUrls() {
        assertNotNull(
            AppUpdater.validateKnownRelease(
                knownRelease(apkUrl = canonical("v5.12.0", "LockWallet.apk")),
                "5.12.0",
            ),
        )
        assertNotNull(
            AppUpdater.validateKnownRelease(
                knownRelease(shaUrl = canonical("v5.12.0", "LockWallet.apk.sha256")),
                "5.12.0",
            ),
        )
        assertNotNull(
            AppUpdater.validateKnownRelease(
                knownRelease(apkUrl = "https://github.com/attacker/EvilWallet/releases/download/v5.13.0/LockWallet.apk"),
                "5.12.0",
            ),
        )
    }

    // --- verifyDownloadedApk: APK manifest versionName bound to the release tag ---

    @Test fun verifyBindsDownloadedApkVersionNameToTag() {
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("valid-apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())

        // Tag v5.13.0, APK manifest says 5.13.0, versionCode newer: accepted.
        val ok = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 33L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 34L, certA, "5.13.0") },
            pinnedOfficialCertSha256Hex = certA,
            expectedVersionName = "5.13.0",
        )
        assertTrue(ok is AppUpdater.VerifyResult.Verified)
        assertEquals(34L, (ok as AppUpdater.VerifyResult.Verified).archiveInfo.longVersionCode)

        // Same tag, but the APK is actually the old 5.12.0 build (versionCode still > installed,
        // SHA-256 and cert still valid): must be rejected — this is the M-34 "old build
        // labelled as new" condition.
        val stale = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 33L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 34L, certA, "5.12.0") },
            pinnedOfficialCertSha256Hex = certA,
            expectedVersionName = "5.13.0",
        )
        assertTrue(stale is AppUpdater.VerifyResult.Rejected)

        // Inspector that cannot report a versionName cannot satisfy a tag binding.
        val unknown = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 33L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 34L, certA) },
            pinnedOfficialCertSha256Hex = certA,
            expectedVersionName = "5.13.0",
        )
        assertTrue(unknown is AppUpdater.VerifyResult.Rejected)
    }

    @Test fun verifyWithoutExpectedVersionNameKeepsLegacyBehaviour() {
        // Callers that pass no expected versionName keep the previous checks only
        // (SHA-256, package, anti-downgrade, cert pin) — no behaviour change there.
        val apk = tmp.newFile("LockWallet.apk").apply { writeBytes("apk-payload".toByteArray()) }
        val sha = sha256Hex(apk.readBytes())
        val res = AppUpdater.verifyDownloadedApk(
            apk, sha, "com.lockwallet.app", 33L, certA,
            AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 34L, certA) },
            pinnedOfficialCertSha256Hex = certA,
        )
        assertTrue(res is AppUpdater.VerifyResult.Verified)
        assertFalse(
            AppUpdater.verifyDownloadedApk(
                apk, sha, "com.lockwallet.app", 33L, certA,
                AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 33L, certA) },
                pinnedOfficialCertSha256Hex = certA,
            ) is AppUpdater.VerifyResult.Verified,
        )
    }
}
