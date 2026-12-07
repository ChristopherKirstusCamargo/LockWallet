package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.KekException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * H-01 regression (TDD — RED on 5.12.0, must turn GREEN with the fix):
 * a legacy PIN_ONLY vault has a KEK without per-use user authentication, so one hardware unwrap
 * returns `dek_pin` in the clear and the 6-digit PIN can then be enumerated offline (Argon2id + HKDF
 * + AES-GCM, no limiter, no biometrics). `LocalSecureProvider.beginNewVault` accepts any AuthMode;
 * only the app entry point (`AppController.sealNewVault`) refuses PIN_ONLY for new vaults.
 *
 * Assumed fix shape (see REPORT.md): the provider itself refuses to create PIN_ONLY vaults, and a
 * legacy vault is migrated to a per-use-authenticated KEK on unlock / KDF migration.
 */
class H01PinOnlyVaultTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()

    /** (1a) New vaults must never be created PIN_ONLY — the provider must enforce it, not just the UI. */
    @Test fun newVaultMustNotBeCreatablePinOnly() {
        val p = LocalSecureProvider(tmp.root, kek, clock)
        val err = runCatching { p.beginNewVault(AuthMode.PIN_ONLY) }.exceptionOrNull()
        assertTrue(
            "H-01: beginNewVault(PIN_ONLY) must be refused by the provider (a KEK without per-use " +
                "authentication must never be created again); got: $err",
            err is CustodyException,
        )
    }

    /**
     * (1b) After a full unlock + KDF migration, the legacy vault's KEK must require user
     * authentication per use: a fresh decryptor must report `requiresUserAuth == true` and an
     * unwrap with no biometric presented must fail with AUTH_REQUIRED — today it succeeds and
     * hands out `dek_pin` (the offline brute-force entry point of H-01).
     */
    @Test fun legacyPinOnlyVaultMustRequireUserAuthenticationAfterUnlockAndMigration() {
        val r = Tst1Support.restorePinOnlyFixture(tmp, kek, clock)
        val id = r.ids.single()
        val p = LocalSecureProvider(r.root, kek, clock)
        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
        u.migration?.let { m ->
            kek.biometricsPresented = 1
            assertTrue("migration must complete", p.completeKdfMigration(m, u.session))
        }
        u.session.close()

        val env = EnvelopeCodec.parse(Tst1Support.envFile(r.root, id).readBytes())
        assertEquals(
            "H-01: the migrated envelope must be PIN_AND_BIOMETRIC, not PIN_ONLY",
            AuthMode.PIN_AND_BIOMETRIC.id, env.authMode,
        )
        assertEquals(
            "H-01: the vault config must follow the migrated KEK",
            AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode(),
        )
        val op = kek.decryptor(env.aliasId(), env.hwIv())
        assertTrue("H-01: the migrated KEK must require user authentication per use", op.requiresUserAuth)
        kek.biometricsPresented = 0
        val err = runCatching { EnvelopeCrypto.unwrapHardware(env, op) }.exceptionOrNull()
        assertTrue(
            "H-01: unwrap without any presented authentication must fail with AUTH_REQUIRED " +
                "(today it returns dek_pin in the clear); got: $err",
            err is KekException && err.kind == KekException.Kind.AUTH_REQUIRED,
        )
    }
}
