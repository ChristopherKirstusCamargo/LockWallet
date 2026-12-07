package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.PinAttemptLimiter.Companion.HOUR
import com.lockwallet.custody.local.storage.AtomicFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H-01: migration of a legacy `PIN_ONLY` vault to a per-use `PIN_AND_BIOMETRIC` KEK. Covers the
 * happy path (one and two wallets), cancellation, preconditions (legacy v1, pending previous copy,
 * paused after reverts), the attempt-limiter surviving the alias change, process death at every
 * durable step, a damaged new envelope reverting the whole vault, and the old KEK being deleted
 * only once every wallet has confirmed the new one.
 */
class KekMigrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private val pin = "483917"
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private class Crash : Error()

    /** Counts every durable step (envelope-level and file-level); throws [Crash] at step number [armAt]. */
    private class Killer {
        var armed = false; var armAt = Int.MAX_VALUE; var seen = 0
        fun step() { if (!armed) return; seen++; if (seen == armAt) throw Crash() }
    }

    private fun provider(killer: Killer? = null, root: File = tmp.root, kekStore: FakeKekStore = kek) =
        LocalSecureProvider(
            root, kekStore, clock,
            atomic = AtomicFiles { killer?.step() },
            kekMigrationHook = { killer?.step() },
        )

    private fun envFile(id: String, root: File = tmp.root) = File(root, "envelopes/$id.lwle")
    private fun prevFile(id: String, root: File = tmp.root) = File(root, "envelopes/$id.lwle.prev")

    private fun createPinOnly(phrase: String = spec, root: File = tmp.root, kekStore: FakeKekStore = kek): String {
        val p = LocalSecureProvider(root, kekStore, clock)
        return PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY)
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray()).id
        }
    }

    private fun addSecondWallet(p: LocalSecureProvider, firstId: String, kekStore: FakeKekStore = kek): String {
        val verification = (unlock(p, firstId, kekStore) as UnlockResult.Success).session.use { it.pinVerification() }
        return PendingMaterial.generate(24).use { other ->
            val t = p.beginSealExisting()
            p.seal(t, other, other.discover(1)[0], "Reserva", verification = verification).id
        }
    }

    private fun unlock(p: LocalSecureProvider, id: String, kekStore: FakeKekStore = kek, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id)
        kekStore.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun words(r: UnlockResult): String = (r as UnlockResult.Success).session.use { s -> s.words().joinToString(" ") { String(it) } }

    /** Unlocks, begins the migration, authorises every envelope cipher, completes. Returns false when not applicable. */
    private fun migrate(p: LocalSecureProvider, id: String, kekStore: FakeKekStore = kek): Boolean {
        val r = unlock(p, id, kekStore) as UnlockResult.Success
        val ticket = p.beginKekMigration(r.session) ?: run { r.session.close(); return false }
        kekStore.biometricsPresented = ticket.ops.size
        return p.completeKekMigration(ticket, r.session).also { r.session.close() }
    }

    private fun aliasOf(id: String, root: File = tmp.root) =
        EnvelopeCodec.parse(envFile(id, root).readBytes()).aliasId()

    // ---------------------------------------------------------------- happy path

    @Test fun pinOnlyVaultMigratesToBiometricKekAndStillOpensWithPin() {
        val id = createPinOnly()
        val oldAlias = aliasOf(id)
        val original = envFile(id).readBytes()
        val p = provider()
        assertTrue(p.kekMigrationAvailable())
        assertTrue(migrate(p, id))
        assertEquals(AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode())
        assertFalse(p.kekMigrationAvailable())
        val migrated = EnvelopeCodec.parse(envFile(id).readBytes())
        assertEquals(2, migrated.version)
        assertEquals(AuthMode.PIN_AND_BIOMETRIC.id, migrated.authMode)
        assertFalse(migrated.aliasId().contentEquals(oldAlias))
        assertFalse("ciphertext fully rewritten", migrated.seedCt().contentEquals(EnvelopeCodec.parse(original).seedCt()))
        assertTrue("previous copy kept until the next full unlock", prevFile(id).exists())

        // The new KEK enforces per-use biometrics: no prompt, no unwrap.
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 0
        assertEquals(CustodyException.Reason.AUTH_REQUIRED,
            (runCatching { p.completeUnlock(t, pin.toCharArray()) }.exceptionOrNull() as CustodyException).reason)

        // PIN + biometrics still opens the same wallet, and that unlock confirms the migration.
        assertEquals(spec, words(unlock(provider(), id)))
        assertFalse(prevFile(id).exists())
        assertFalse("old KEK deleted once the migration is confirmed", kek.exists(oldAlias))
        assertEquals(spec, words(unlock(provider(), id)))
    }

    @Test fun twoWalletVaultMigratesAtomicallyAndOldKekSurvivesUntilBothConfirm() {
        val first = createPinOnly()
        val p = provider()
        val second = addSecondWallet(p, first)
        val oldAlias = aliasOf(first)
        assertEquals(oldAlias.toList(), aliasOf(second).toList())
        assertTrue(migrate(p, first))
        assertEquals(AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode())
        assertTrue(prevFile(first).exists())
        assertTrue(prevFile(second).exists())

        // Confirming the first wallet alone must not delete the old KEK: the second wallet still needs it.
        assertEquals(spec, words(unlock(provider(), first)))
        assertFalse(prevFile(first).exists())
        assertTrue(prevFile(second).exists())
        assertTrue(kek.exists(oldAlias))

        // Confirming the second wallet deletes the old KEK, and both wallets still open.
        (unlock(provider(), second) as UnlockResult.Success).session.use { assertEquals(24, it.words().size) }
        assertFalse(prevFile(second).exists())
        assertFalse(kek.exists(oldAlias))
        assertEquals(spec, words(unlock(provider(), first)))
    }

    @Test fun newWalletSealedAfterMigrationUsesTheNewKek() {
        val first = createPinOnly()
        val p = provider()
        assertTrue(migrate(p, first))
        val newAlias = aliasOf(first)
        val second = addSecondWallet(p, first)
        val env = EnvelopeCodec.parse(envFile(second).readBytes())
        assertArrayEquals(newAlias, env.aliasId())
        assertEquals(AuthMode.PIN_AND_BIOMETRIC.id, env.authMode)
        (unlock(provider(), second) as UnlockResult.Success).session.use { assertEquals(24, it.words().size) }
    }

    // ---------------------------------------------------------------- cancellation and preconditions

    @Test fun cancelDeletesNewKekAndLeavesOldVaultUntouched() {
        val id = createPinOnly()
        val original = envFile(id).readBytes()
        val oldAlias = aliasOf(id)
        val p = provider()
        val r = unlock(p, id) as UnlockResult.Success
        val ticket = p.beginKekMigration(r.session)!!
        assertTrue(kek.exists(ticket.newAliasId))
        p.cancelKekMigration(ticket)
        r.session.close()
        assertFalse(kek.exists(ticket.newAliasId))
        assertArrayEquals(original, envFile(id).readBytes())
        assertEquals(AuthMode.PIN_ONLY, p.vaultAuthMode())
        assertTrue(p.kekMigrationAvailable())
        // The old vault still opens without any biometrics.
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 0
        assertEquals(spec, (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session.use { s ->
            s.words().joinToString(" ") { String(it) }
        })
        assertArrayEquals(oldAlias, aliasOf(id))
    }

    @Test fun migrationWithoutBiometricAuthorisationFailsAndLeavesOldVaultUntouched() {
        val id = createPinOnly()
        val original = envFile(id).readBytes()
        val p = provider()
        val r = unlock(p, id) as UnlockResult.Success
        val ticket = p.beginKekMigration(r.session)!!
        kek.biometricsPresented = 0 // no BiometricPrompt authorisation for the new KEK
        assertFalse(p.completeKekMigration(ticket, r.session))
        r.session.close()
        assertFalse(kek.exists(ticket.newAliasId))
        assertArrayEquals(original, envFile(id).readBytes())
        assertEquals(AuthMode.PIN_ONLY, p.vaultAuthMode())
        assertTrue("a failed migration can be retried", p.kekMigrationAvailable())
    }

    @Test fun migrationRefusedWhileLegacyV1EnvelopesExist() {
        val id = createPinOnly()
        LegacyV1.downgrade(tmp.root, kek, id, pin, spec)
        assertEquals(1, EnvelopeCodec.parse(envFile(id).readBytes()).version)
        val p = provider()
        assertFalse(p.kekMigrationAvailable())
        val r = unlock(p, id) as UnlockResult.Success
        assertNull(p.beginKekMigration(r.session))
        r.session.close()
    }

    @Test fun migrationRefusedWhileAPreviousCopyIsPending() {
        val first = createPinOnly()
        val p = provider()
        val second = addSecondWallet(p, first)
        // A previous copy pending confirmation for any wallet blocks the whole vault migration.
        prevFile(second).writeBytes(envFile(second).readBytes())
        assertFalse(p.kekMigrationAvailable())
        // Unlocking the *other* wallet confirms only its own copy, so the migration stays refused.
        val r = unlock(p, first) as UnlockResult.Success
        assertFalse(p.kekMigrationAvailable())
        assertNull(p.beginKekMigration(r.session))
        r.session.close()
        // Once the second wallet is unlocked and its copy confirmed, the migration is offered.
        assertEquals(24, (unlock(p, second) as UnlockResult.Success).session.use { it.words().size })
        assertTrue(p.kekMigrationAvailable())
    }

    @Test fun migrationBlockedAfterTwoReverts() {
        val id = createPinOnly()
        File(tmp.root, "envelopes").mkdirs()
        File(tmp.root, "envelopes/kek-migration.blocked").writeText("2")
        val p = provider()
        assertFalse(p.kekMigrationAvailable())
        val r = unlock(p, id) as UnlockResult.Success
        assertNull(p.beginKekMigration(r.session))
        r.session.close()
    }

    @Test fun beginRequiresAPinSession() {
        // A biometric (view-only) session cannot vouch for the PIN: begin must refuse it, even
        // though the same vault migrates fine from a PIN session afterwards.
        val bioKeys = FakeBioKeyStore()
        val p = LocalSecureProvider(tmp.root, kek, clock, bioKeys = bioKeys)
        val id = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY)
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray()).id
        }
        val pinSession = (unlock(p, id) as UnlockResult.Success).session
        p.enableBiometricUnlock(pinSession)
        pinSession.close()
        val bioTicket = p.beginBiometricUnlock(id)
        bioKeys.biometrics = 1
        val bioSession = p.completeBiometricUnlock(bioTicket)
        assertFalse(bioSession.viaPin)
        val ex = runCatching { p.beginKekMigration(bioSession) }.exceptionOrNull() as CustodyException
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, ex.reason)
        bioSession.close()
        assertTrue(p.kekMigrationAvailable())
        assertTrue(migrate(p, id))
        assertEquals(AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode())
    }

    // ---------------------------------------------------------------- limiter survives the alias change

    @Test fun pinLimiterStillWorksAfterMigrationInsteadOfMaxLockout() {
        val id = createPinOnly()
        val p = provider()
        assertTrue(migrate(p, id))
        assertEquals(0, p.attempts.failures())
        for (i in 1..4) assertEquals(5 - i, (unlock(p, id, pinText = "000001") as UnlockResult.Failed).attemptsBeforeLockout)
        val fifth = unlock(p, id, pinText = "000001") as UnlockResult.Failed
        assertEquals(HOUR, fifth.lockoutMs)
        clock.elapsed += HOUR
        assertEquals(spec, words(unlock(p, id)))
    }

    // ---------------------------------------------------------------- unconfirmed migration: failure and revert

    @Test fun wrongPinAfterMigrationDoesNotRevert() {
        val id = createPinOnly()
        val p = provider()
        assertTrue(migrate(p, id))
        val migrated = envFile(id).readBytes()
        val prev = prevFile(id).readBytes()
        assertTrue(unlock(p, id, pinText = "000001") is UnlockResult.Failed)
        assertArrayEquals(migrated, envFile(id).readBytes())
        assertArrayEquals(prev, prevFile(id).readBytes())
        assertEquals(AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode())
        assertEquals(spec, words(unlock(p, id)))
        assertFalse(prevFile(id).exists())
    }

    @Test fun damagedNewEnvelopeRevertsWholeVaultToOldKek() {
        val first = createPinOnly()
        val p = provider()
        val second = addSecondWallet(p, first)
        val oldAlias = aliasOf(first)
        val originalFirst = envFile(first).readBytes()
        val originalSecond = envFile(second).readBytes()
        assertTrue(migrate(p, first))
        // Damage the hardware layer of one new envelope while its previous copy is still pending.
        val f = envFile(first); val b = f.readBytes()
        b[b.size - 3] = (b[b.size - 3].toInt() xor 0x40).toByte(); f.writeBytes(b)

        val q = provider()
        assertTrue("first attempt reports a failure", unlock(q, first) is UnlockResult.Failed)
        // Vault-wide revert: both wallets back on the old KEK, registry back to PIN_ONLY.
        assertEquals(AuthMode.PIN_ONLY, q.vaultAuthMode())
        assertArrayEquals(originalFirst, envFile(first).readBytes())
        assertArrayEquals(originalSecond, envFile(second).readBytes())
        assertFalse(prevFile(first).exists())
        assertFalse(prevFile(second).exists())
        assertArrayEquals(oldAlias, aliasOf(first))
        // The old vault opens again with the same PIN and no biometrics.
        val t = q.beginUnlock(first)
        kek.biometricsPresented = 0
        assertEquals(spec, (q.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session.use { s ->
            s.words().joinToString(" ") { String(it) }
        })
        assertEquals(1, File(tmp.root, "envelopes/kek-migration.blocked").readText().trim().toInt())
    }

    // ---------------------------------------------------------------- process death at every durable step

    private fun sweep() {
        var step = 1
        var crashes = 0
        while (true) {
            val root = tmp.newFolder()
            val k = FakeKekStore()
            val id = createPinOnly(root = root, kekStore = k)
            val original = envFile(id, root).readBytes()
            val oldAlias = aliasOf(id, root)
            val killer = Killer().also { it.armAt = step }
            val p = LocalSecureProvider(root, k, clock,
                atomic = AtomicFiles { killer.step() }, kekMigrationHook = { killer.step() })
            val r = run {
                val t = p.beginUnlock(id); k.biometricsPresented = 1
                p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success
            }
            val ticket = checkNotNull(p.beginKekMigration(r.session))
            val newAlias = ticket.newAliasId.copyOf()
            killer.armed = true
            k.biometricsPresented = 1
            val died = try { p.completeKekMigration(ticket, r.session); false } catch (_: Crash) { true }
            r.session.close()
            if (!died) { assertTrue("sweep must have crossed several steps", crashes >= 6); return }
            crashes++

            // "Restart": a new provider must find a readable wallet, whatever the moment of death was.
            val q = LocalSecureProvider(root, k, clock)
            val res = run {
                val t = q.beginUnlock(id); k.biometricsPresented = 1
                q.completeUnlock(t, pin.toCharArray())
            }
            val unlocked = when (res) {
                is UnlockResult.LockedOut -> {
                    // A crash between the two limiter-file writes leaves the documented fail-closed
                    // 24 h lockout; it self-heals and the right PIN then opens the vault.
                    clock.elapsed += 24 * HOUR
                    val t = q.beginUnlock(id); k.biometricsPresented = 1
                    q.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success
                }
                is UnlockResult.Success -> res
                else -> throw AssertionError("step $step: unexpected unlock result $res")
            }
            assertEquals("step $step", spec, unlocked.session.use { s -> s.words().joinToString(" ") { String(it) } })
            when (q.vaultAuthMode()) {
                AuthMode.PIN_ONLY -> {
                    assertEquals("step $step", oldAlias.toList(), aliasOf(id, root).toList())
                    assertArrayEquals("step $step", original, envFile(id, root).readBytes())
                }
                AuthMode.PIN_AND_BIOMETRIC -> {
                    assertEquals("step $step", newAlias.toList(), aliasOf(id, root).toList())
                    assertNotEquals("step $step", original.toList(), envFile(id, root).readBytes().toList())
                }
                else -> throw AssertionError("step $step: no vault auth mode")
            }
            // One more unlock settles any pending confirmation; the vault converges either way.
            val t3 = q.beginUnlock(id); k.biometricsPresented = 1
            (q.completeUnlock(t3, pin.toCharArray()) as UnlockResult.Success).let { x -> x.session.close() }
            assertFalse("step $step", prevFile(id, root).exists())
            assertEquals(emptyList<String>(), root.resolve("envelopes").list()!!.filter { it.endsWith(".tmp") || it.contains(".tmp") })
            step++
        }
    }

    @Test fun processDeathAtEveryStepOfAKekMigrationKeepsTheWalletReadable() = sweep()

    // ---------------------------------------------------------------- real 5.10.0 installation

    @Test fun realFiveTenPinOnlyInstallationMigratesAfterKdfUpgrade() {
        // The 5.10.0 fixture is PIN_ONLY v1: the KEK migration is refused until the KDF upgrade
        // has run (which is automatic after a PIN unlock), then it migrates like any legacy vault.
        val src = File(checkNotNull(KekMigrationTest::class.java.getResource("/r5/v5100-pinonly-1w")).toURI())
        val root = tmp.newFolder()
        src.copyRecursively(root, overwrite = true)
        val props = java.util.Properties().also { pr -> File(root, "manifest.properties").inputStream().use(pr::load) }
        File(root, "manifest.properties").delete()
        val alias = props.getProperty("aliasId").hex()
        val mode = checkNotNull(AuthMode.ofId(props.getProperty("authMode").toInt()))
        assertEquals(AuthMode.PIN_ONLY, mode)
        kek.put(alias, props.getProperty("kek").hex(), mode)
        kek.createAttemptMacKey(alias)
        val p = LocalSecureProvider(root, kek, clock)
        p.attempts.recordSuccess()
        val id = props.getProperty("wallets").split(',').single()
        val phrase = props.getProperty("phrase0")
        val pinText = props.getProperty("pin")
        assertFalse("v1 envelope blocks the KEK migration", p.kekMigrationAvailable())

        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, pinText.toCharArray()) as UnlockResult.Success
        assertEquals(phrase, u.session.words().joinToString(" ") { String(it) })
        assertTrue(p.completeKdfMigration(checkNotNull(u.migration), u.session))
        u.session.close()
        assertTrue("v2 envelope unblocks the KEK migration", p.kekMigrationAvailable())

        assertTrue(migrate(p, id))
        assertEquals(AuthMode.PIN_AND_BIOMETRIC, p.vaultAuthMode())
        val q = LocalSecureProvider(root, kek, clock)
        assertEquals(phrase, words(unlock(q, id)))
    }
}
