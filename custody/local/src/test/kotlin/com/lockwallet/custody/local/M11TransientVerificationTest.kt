package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.KekException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * M-11 regression (TDD — RED on 5.12.0, must turn GREEN with the fix): in `completeKdfMigration`
 * the hardware verification is `runCatching { ... }.getOrDefault(false)`, which collapses *any*
 * exception — including a transient Keystore `UNAVAILABLE`/`AUTH_REQUIRED` — into "not proven",
 * and the `else` branch reverts a good migration and consumes one of the two M-01 revert strikes.
 * The return value of `revertToPrevious()` is also ignored: if the revert fails, the disk stays on
 * the (good, unproven) v2 file while `session.replaceHeader(old.header())` makes the session claim
 * the old v1 header.
 *
 * Assumed fix shape (see REPORT.md): a transient verification failure must NOT revert — the v2
 * file stays promoted-but-unconfirmed (like the biometric path, confirmed at the next full unlock)
 * and no strike is consumed; and if a revert is attempted and fails, the session must keep the
 * on-disk header instead of claiming the old one.
 *
 * Transient failure is injected through `FakeKekStore.failNextOp` (test-only hook in TestSupport).
 */
class M11TransientVerificationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()

    private fun version(root: java.io.File, id: String) =
        EnvelopeCodec.parse(Tst1Support.envFile(root, id).readBytes()).version

    private fun words(r: UnlockResult.Success): String =
        r.session.use { it.words().joinToString(" ") { String(c) } }

    /**
     * (6a) A transient Keystore UNAVAILABLE exactly in the verification window must not revert a
     * good migration and must not consume a revert strike: the v2 file stays, the previous copy
     * stays (unconfirmed), the session header matches the disk, and a retry with a healthy
     * Keystore confirms the upgrade.
     */
    @Test fun transientHardwareFailureMustNotRevertAGoodMigration() {
        val r = Tst1Support.restorePinOnlyFixture(tmp, kek, clock)
        val id = r.ids.single()
        val p = LocalSecureProvider(r.root, kek, clock)
        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
        val ticket = checkNotNull(u.migration)
        // Transient Keystore outage for the verification decryptor only (the next op creation).
        kek.failNextOp = KekException(KekException.Kind.UNAVAILABLE)
        p.completeKdfMigration(ticket, u.session)

        assertEquals(
            "M-11: a transient verification failure must keep the good v2 file (not revert to v1)",
            2, version(r.root, id),
        )
        assertTrue(
            "M-11: the previous copy must be kept — the upgrade stays unconfirmed, like the biometric path",
            Tst1Support.prevFile(r.root, id).exists(),
        )
        assertFalse(
            "M-11: a transient failure must not consume a revert strike (upgrade.blocked)",
            Tst1Support.blockFile(r.root).exists(),
        )
        assertArrayEquals(
            "M-11: the session header must match the on-disk header",
            EnvelopeCodec.parse(Tst1Support.envFile(r.root, id).readBytes()).header(),
            u.session.header,
        )
        u.session.close()

        // Retry with a healthy Keystore: the pending upgrade confirms and the wallet opens.
        val q = LocalSecureProvider(r.root, kek, clock)
        val u2 = q.completeUnlock(q.beginUnlock(id), r.pin.toCharArray()) as UnlockResult.Success
        assertEquals(r.phrase, words(u2))
        assertFalse("retry must confirm and discard the previous copy", Tst1Support.prevFile(r.root, id).exists())
        assertEquals(2, version(r.root, id))
    }

    /**
     * (6b) If the verification fails transiently AND the revert itself fails (here: the previous
     * copy is gone, so `revertToPrevious()` returns false), the session must not claim the old
     * header while the disk holds the v2 file. Today the ignored `false` leaves exactly that
     * divergence: the next biometric record would bind to the wrong header until the next PIN unlock.
     */
    @Test fun failedRevertMustNotLeaveTheSessionClaimingTheOldHeader() {
        val r = Tst1Support.restorePinOnlyFixture(tmp, kek, clock)
        val id = r.ids.single()
        val p = LocalSecureProvider(r.root, kek, clock, upgradeHook = { step ->
            if (step == UpgradeStep.PROMOTED) {
                // The previous copy disappears between promotion and verification, and the
                // Keystore goes transiently unavailable in the same window.
                Tst1Support.prevFile(r.root, id).delete()
                kek.failNextOp = KekException(KekException.Kind.UNAVAILABLE)
            }
        })
        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
        val ticket = checkNotNull(u.migration)
        p.completeKdfMigration(ticket, u.session)

        val disk = EnvelopeCodec.parse(Tst1Support.envFile(r.root, id).readBytes())
        assertEquals("setup: the disk must still hold the unproven v2 file (revert had nothing to restore)", 2, disk.version)
        assertArrayEquals(
            "M-11: when the revert fails, the session must keep the on-disk v2 header — " +
                "it must not claim the old v1 header while the disk is v2",
            disk.header(),
            u.session.header,
        )
        u.session.close()
        // The wallet still opens with the PIN afterwards (no lock-out caused by the failed revert).
        val q = LocalSecureProvider(r.root, kek, clock)
        val u2 = q.completeUnlock(q.beginUnlock(id), r.pin.toCharArray()) as UnlockResult.Success
        assertEquals(r.phrase, words(u2))
    }
}
