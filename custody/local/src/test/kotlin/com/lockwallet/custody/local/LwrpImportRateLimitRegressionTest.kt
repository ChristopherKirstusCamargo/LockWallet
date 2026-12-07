package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.RecoveryException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * L-57 regression tests (TDD: RED on 5.12.0, GREEN after the fix).
 *
 * Finding: [LocalSecureProvider.openRecoveryPackage] never calls `gate()`, has no counter and
 * no delay — the only `gate()` in the file guards PIN unlock (`completeUnlock`). `submitLwrp`
 * only has the `busy` guard from `launchOp`, which prevents concurrent attempts, not sequential
 * ones. LWRP import attempts are therefore unlimited through the UI; each attempt costs one
 * Argon2id + AES-GCM. (The audit notes the in-app value is marginal — an attacker holding the
 * file can brute-force offline anyway — but the UI must still not offer an unbounded oracle,
 * and the fix aligns import with the PIN policy the codebase already enforces.)
 *
 * Contract the RED test asserts (mirroring [com.lockwallet.custody.local.pin.PinAttemptLimiter],
 * `FREE_ATTEMPTS = 5`): after 5 consecutive failed LWRP imports, further attempts — even with
 * the CORRECT password — must be rejected with a DISTINCT [RecoveryException.Reason] (not
 * `OPEN_FAILED`), until the lockout expires. The test deliberately does NOT name the new enum
 * constant (e.g. `RATE_LIMITED` / `LOCKED_OUT`) so it compiles before the fix; the fix must
 * add such a reason and the test accepts any reason other than `OPEN_FAILED`/`NOT_A_PACKAGE`.
 * The companion guard test pins the threshold: 4 failures must still allow a correct import.
 */
class LwrpImportRateLimitRegressionTest {

    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)

    /** Legacy v1 oracle fixture: cheap Argon2id profile, so repeated attempts stay fast in tests. */
    private val v1Case = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases")[0].asJsonObject
    private val v1File: ByteArray get() = v1Case["file_hex"].asString.hex()
    private val correctPassword: CharArray get() = v1Case["password"].asString.toCharArray()
    private val wrongPassword: CharArray get() = "wrong password words here 0001".toCharArray()

    private fun failedImport(p: LocalSecureProvider): RecoveryException.Reason {
        val err = runCatching { p.openRecoveryPackage(v1File, wrongPassword) }.exceptionOrNull()
        assertTrue("wrong password must fail the import, got: $err", err is RecoveryException)
        return (err as RecoveryException).reason
    }

    /** RED on 5.12.0: after 5 failed imports the correct password still opens the package. */
    @Test
    fun fiveFailedImportsLockOutFurtherAttempts() {
        val p = provider()
        repeat(5) { attempt ->
            assertEquals(
                "failed import #${attempt + 1} must report OPEN_FAILED",
                RecoveryException.Reason.OPEN_FAILED,
                failedImport(p),
            )
        }
        // The 6th attempt — even with the CORRECT password — must now be rate-limited, not open.
        val err = runCatching { p.openRecoveryPackage(v1File, correctPassword) }.exceptionOrNull()
        assertTrue(
            "L-57: after 5 failed LWRP imports, further attempts must be rate-limited " +
                "(got ${if (err == null) "success — the package opened" else err})",
            err is RecoveryException,
        )
        assertNotEquals(
            "L-57: the lockout must be a distinct reason, not OPEN_FAILED (wrong password) " +
                "nor NOT_A_PACKAGE (corrupt file)",
            RecoveryException.Reason.OPEN_FAILED,
            (err as RecoveryException).reason,
        )
        assertNotEquals(
            RecoveryException.Reason.NOT_A_PACKAGE,
            (err as RecoveryException).reason,
        )
    }

    /** Guard (GREEN on 5.12.0, must stay green): below the threshold the correct password still opens. */
    @Test
    fun fourFailedImportsStillAllowCorrectPassword() {
        val p = provider()
        repeat(4) { failedImport(p) }
        p.openRecoveryPackage(v1File, correctPassword).use { material ->
            assertTrue("correct password must still open after 4 failures", material.isMnemonic)
            assertEquals(
                v1Case["pubkey_hex"].asString.hex().toList(),
                material.suggested?.address?.toByteArray()?.toList(),
            )
        }
    }

    /** Guard (GREEN on 5.12.0, must stay green): a single wrong password is OPEN_FAILED, not a lockout. */
    @Test
    fun singleFailedImportIsOpenFailed() {
        assertEquals(RecoveryException.Reason.OPEN_FAILED, failedImport(provider()))
    }
}
