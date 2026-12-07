package com.lockwallet.custody.local

import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.Pin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * M-02 regression (TDD — RED on 5.12.0, must turn GREEN with the fix): `Pin.isTrivial` has
 * verifiable gaps — `pairedRun` and the calendar-date checks only run for 6-digit PINs, so weak
 * PINs pass: `123321` (palindrome), `159753` (keyboard diagonal), `199001` (year+month),
 * `11112222` and `01011990` (8 digits: the 6-digit checks never run). There is also no blocklist
 * of common PINs, and the check only runs at new-vault `seal` time (never revalidated).
 */
class M02TrivialPinTest {
    @get:Rule val tmp = TemporaryFolder()
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    /** (5a) The five weak PINs named in the audit must be rejected as trivial. */
    @Test fun knownWeakPinsMustBeTrivial() {
        for (pin in listOf("123321", "159753", "199001", "11112222", "01011990")) {
            assertTrue("M-02: $pin must be rejected as trivial", Pin.isTrivial(pin.toCharArray()))
        }
    }

    /** (5b) PINs the current check already rejects must stay rejected (no regression in the fix). */
    @Test fun alreadyRejectedPinsStayRejected() {
        for (pin in listOf("123456", "654321", "111111", "000000", "121212", "112233", "123123")) {
            assertTrue("$pin must stay trivial", Pin.isTrivial(pin.toCharArray()))
        }
    }

    /** (5c) Genuinely strong PINs (including the ones the other custody tests use) must stay accepted. */
    @Test fun strongPinsStayAccepted() {
        for (pin in listOf("483917", "839174", "902615", "739164", "48151623")) {
            assertFalse("$pin must not be trivial", Pin.isTrivial(pin.toCharArray()))
        }
    }

    /**
     * (5d) `seal` must refuse a new vault with any of the weak PINs (WEAK_PIN). A fresh provider
     * per PIN: on 5.12.0 the seal *succeeds*, so the next PIN would hit VAULT_EXISTS instead.
     */
    @Test fun sealMustRejectWeakPins() {
        for (pin in listOf("123321", "159753", "199001", "11112222", "01011990")) {
            val kek = FakeKekStore()
            val p = LocalSecureProvider(tmp.newFolder(), kek, FakeClock())
            val err = runCatching {
                PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
                    val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC); kek.biometricsPresented = 1
                    p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
                }
            }.exceptionOrNull()
            assertTrue(
                "M-02: seal with PIN $pin must fail with WEAK_PIN; got: $err",
                err is CustodyException && err.reason == CustodyException.Reason.WEAK_PIN,
            )
        }
    }
}
