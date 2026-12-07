package com.lockwallet.app

import com.lockwallet.app.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * M-34 regression tests (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * Finding: [AppUpdater.parseReleaseJson] never reads `prerelease`/`draft`, accepts any asset
 * named `LockWallet.apk`/`LockWallet.apk.sha256` whose URL merely passes [AppUpdater.validateUpdateUrl]
 * (HTTPS + pinned host only — nothing binds the URL to this repo or to this tag), and
 * [AppUpdater.isNewerTag] returns `null` for a tag outside `^[0-9]+(\.[0-9]+){0,3}$`, which
 * [AppUpdater.checkInBackground] treats as "not older" → `Phase.Available`. A non-parseable tag
 * is therefore offered as an update, and a release whose assets belong to another tag (or
 * another repo on github.com) is accepted as if it were this release.
 *
 * Partial refutation recorded in the audit (kept here as context, not as an excuse): the
 * `/releases/latest` endpoint itself returns only the most recent non-prerelease, non-draft
 * release, so a prerelease/draft is not offered in practice today — but the code does not
 * verify the flags (defense in depth), and the tag/asset binding gap remains fully live.
 *
 * The RED tests assert rejection at the parse level ([AppUpdater.parseReleaseJson] throws),
 * which also makes the `isNewerTag == null → Available` path unreachable through
 * `fetchLatestRelease`. If the fix instead keeps parsing lenient and hardens only
 * `checkInBackground` (unparseable tag → `Failed`/`UpToDate`, never `Available`), these
 * parse-level tests must be updated to assert that decision — the contract is "an
 * unparseable tag, a prerelease/draft, or an asset not bound to this tag+repo is never
 * offered as an update", not the exact layer that rejects it.
 *
 * Existing coverage in [AppUpdaterTest] (URL/host pinning, SHA-256, cert pin, anti-downgrade,
 * release JSON requiring both official assets) is untouched and must keep passing.
 */
@RunWith(RobolectricTestRunner::class)
class AppUpdaterM34RegressionTest {

    private val repo = "https://github.com/ChristopherKirstusCamargo/LockWallet/releases/download"

    private fun releaseJson(
        tag: String = "v5.4.0",
        prerelease: Boolean? = null,
        draft: Boolean? = null,
        apkUrl: String = "$repo/v5.4.0/LockWallet.apk",
        shaUrl: String = "$repo/v5.4.0/LockWallet.apk.sha256",
    ): String = buildString {
        append("""{"tag_name": "$tag", "body": "Security update"""")
        if (prerelease != null) append(""", "prerelease": $prerelease""")
        if (draft != null) append(""", "draft": $draft""")
        append(
            """, "assets": [
                {"name": "LockWallet.apk", "browser_download_url": "$apkUrl"},
                {"name": "LockWallet.apk.sha256", "browser_download_url": "$shaUrl"}
              ]
            }""",
        )
    }

    private fun parseFails(json: String): Boolean = runCatching { AppUpdater.parseReleaseJson(json) }.isFailure

    /** RED on 5.12.0: a tag that is not a plain dotted version parses fine and is offered as an update. */
    @Test
    fun unparseableTagIsRejected() {
        for (tag in listOf("banana", "release-candidate", "vX.Y", "v5.4.0-beta.1", "5.4.0-rc1", "")) {
            assertTrue(
                "M-34: tag '$tag' must be rejected (isNewerTag returns null for it and checkInBackground offers it as Available)",
                parseFails(releaseJson(tag = tag)),
            )
        }
    }

    /** RED on 5.12.0: `prerelease: true` is never read, so a prerelease would be accepted as a release. */
    @Test
    fun prereleaseIsRejected() {
        assertTrue(
            "M-34: a prerelease must never be offered as an update",
            parseFails(releaseJson(prerelease = true)),
        )
        // A normal release (explicit prerelease: false) must still parse — guard.
        assertFalse(parseFails(releaseJson(prerelease = false)))
    }

    /** RED on 5.12.0: `draft: true` is never read, so a draft would be accepted as a release. */
    @Test
    fun draftIsRejected() {
        assertTrue(
            "M-34: a draft must never be offered as an update",
            parseFails(releaseJson(draft = true)),
        )
        assertFalse(parseFails(releaseJson(draft = false)))
    }

    /** RED on 5.12.0: the APK asset URL is not bound to the release tag. */
    @Test
    fun apkAssetUrlMustBeBoundToTag() {
        assertTrue(
            "M-34: tag v5.4.0 with an APK asset from v5.3.0 must be rejected (stale build labelled as new)",
            parseFails(releaseJson(apkUrl = "$repo/v5.3.0/LockWallet.apk")),
        )
        assertTrue(
            "M-34: tag v5.4.0 with a .sha256 asset from v5.3.0 must be rejected",
            parseFails(releaseJson(shaUrl = "$repo/v5.3.0/LockWallet.apk.sha256")),
        )
    }

    /** RED on 5.12.0: the asset URL is not bound to this repo — any github.com repo passes validateUpdateUrl. */
    @Test
    fun assetUrlsMustBelongToThisRepo() {
        val otherRepo = "https://github.com/OtherOrg/OtherWallet/releases/download/v5.4.0"
        assertTrue(
            "M-34: APK asset from another repo must be rejected",
            parseFails(releaseJson(apkUrl = "$otherRepo/LockWallet.apk")),
        )
        assertTrue(
            "M-34: .sha256 asset from another repo must be rejected",
            parseFails(releaseJson(shaUrl = "$otherRepo/LockWallet.apk.sha256")),
        )
    }

    /** Guard (GREEN on 5.12.0, must stay green): a well-formed release for this repo+tag still parses. */
    @Test
    fun wellFormedReleaseStillParses() {
        val parsed = AppUpdater.parseReleaseJson(releaseJson())
        assertEquals("v5.4.0", parsed.tagName)
        assertEquals("$repo/v5.4.0/LockWallet.apk", parsed.apkUrl)
        assertEquals("$repo/v5.4.0/LockWallet.apk.sha256", parsed.sha256Url)
    }

    /** Guard (GREEN on 5.12.0, must stay green): the version comparison itself is correct for parseable tags. */
    @Test
    fun isNewerTagComparisonForParseableTags() {
        assertEquals(true, AppUpdater.isNewerTag("v5.13.0", "5.12.0"))
        assertEquals(false, AppUpdater.isNewerTag("v5.12.0", "5.12.0"))
        assertEquals(false, AppUpdater.isNewerTag("v5.11.0", "5.12.0"))
        assertEquals(true, AppUpdater.isNewerTag("5.13", "5.12.0"))
    }
}
