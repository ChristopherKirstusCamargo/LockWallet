package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.AuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * H-01 regression (TDD — RED on 5.12.0, must turn GREEN with the fix): the v1→v2 KDF migration
 * preserves `authMode`/`aliasId`/`pinSalt` by an explicit `check` (`completeKdfMigration`), and
 * `upgradeToV2` does no re-keying — so a migrated vault keeps the PIN_ONLY KEK without per-use
 * authentication and the offline brute-force entry point survives the migration.
 *
 * Assumed fix shape (see REPORT.md): the migration re-keys the vault to a fresh biometric-gated
 * KEK (new alias), writes the envelope with `authMode == PIN_AND_BIOMETRIC`, and updates the
 * registry vault config to match.
 */
class H01MigrationPreservesPinOnlyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()

    /** (2) A v1→v2 migration must upgrade the auth mode, not preserve PIN_ONLY. */
    @Test fun migrationMustNotPreservePinOnlyAuthMode() {
        val r = Tst1Support.restorePinOnlyFixture(tmp, kek, clock)
        val id = r.ids.single()
        val p = LocalSecureProvider(r.root, kek, clock)
        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
        val ticket = checkNotNull(u.migration)
        val oldAlias = ticket.envelope.aliasId()
        assertEquals("setup: fixture envelope is PIN_ONLY", AuthMode.PIN_ONLY.id, ticket.envelope.authMode)
        kek.biometricsPresented = 1
        assertTrue("migration must complete", p.completeKdfMigration(ticket, u.session))
        u.session.close()

        val migrated = EnvelopeCodec.parse(Tst1Support.envFile(r.root, id).readBytes())
        assertEquals(2, migrated.version)
        assertEquals(
            "H-01: v1→v2 migration must upgrade the vault to PIN_AND_BIOMETRIC, not preserve PIN_ONLY",
            AuthMode.PIN_AND_BIOMETRIC.id, migrated.authMode,
        )
        assertFalse(
            "H-01: the migration must re-key (a Keystore key cannot change mode in place — a new alias is required)",
            oldAlias.contentEquals(migrated.aliasId()),
        )
        assertTrue(
            "H-01: the migrated vault's KEK must require user authentication per use",
            kek.decryptor(migrated.aliasId(), migrated.hwIv()).requiresUserAuth,
        )
        assertEquals(
            "H-01: the vault config must follow the migrated KEK",
            AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode(),
        )
        // The migrated vault still opens with the same PIN and phrase.
        val q = LocalSecureProvider(r.root, kek, clock)
        val u2 = q.completeUnlock(q.beginUnlock(id).also { kek.biometricsPresented = 1 }, r.pin.toCharArray()) as UnlockResult.Success
        assertEquals(r.phrase, u2.session.use { it.words().joinToString(" ") { String(c) } })
    }
}
