package com.lockwallet.custody.local

import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.storage.WalletState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regressions for the v5.13.0 T1 triage (custody / envelope / residue lot): M-01, M-04, M-05, M-06,
 * M-07, M-08, M-11, L-13 and L-14. Each test names the finding it pins.
 */
class CustodyResidueTriageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private val pin = "483917"
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)
    private fun envFile(id: String) = File(tmp.root, "envelopes/$id.lwle")
    private fun prevFile(id: String) = File(tmp.root, "envelopes/$id.lwle.prev")
    private fun blockFile() = File(tmp.root, "envelopes/upgrade.blocked")
    private fun version(id: String) = EnvelopeCodec.parse(envFile(id).readBytes()).version
    private fun reason(block: () -> Unit) = (runCatching(block).exceptionOrNull() as CustodyException).reason

    private fun create(mode: AuthMode, phrase: String = spec): String {
        val p = provider()
        return PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            val t = p.beginNewVault(mode)
            kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray()).id
        }
    }

    private fun legacyWallet(mode: AuthMode): String {
        val id = create(mode)
        LegacyV1.downgrade(tmp.root, kek, id, pin, spec)
        assertEquals(1, version(id))
        return id
    }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun words(r: UnlockResult): String =
        (r as UnlockResult.Success).session.use { s -> s.words().joinToString(" ") { String(it) } }

    /** Leaves a PIN_ONLY wallet whose v2 file is promoted but not yet confirmed (death right after promotion). */
    private fun unconfirmedPinOnly(): String {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val p = LocalSecureProvider(tmp.root, kek, clock, upgradeHook = { if (it == UpgradeStep.PROMOTED) throw MigrationCrash() })
        val r = unlock(p, id) as UnlockResult.Success
        runCatching { p.completeKdfMigration(r.migration!!, r.session) }.also { assertTrue(it.exceptionOrNull() is MigrationCrash) }
        r.session.close()
        assertEquals(2, version(id)); assertTrue(prevFile(id).exists())
        return id
    }

    private class MigrationCrash : Error()

    // ---------------------------------------------------------------- M-01: the upgrade block expires

    @Test fun upgradeBlockExpiresAfterThirtyDaysWithoutANewRevert() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        blockFile().writeText("2")
        blockFile().setLastModified(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        val r = unlock(provider(), id) as UnlockResult.Success
        assertNotNull("an expired block must offer the migration again", r.migration)
        r.session.close()
        assertFalse("the expired block is reset, not kept", blockFile().exists())
    }

    // ---------------------------------------------------------------- M-04: orphan envelopes are reclaimed

    @Test fun startupReclaimsOrphanEnvelopesButKeepsLiveOnes() {
        val a = create(AuthMode.PIN_ONLY)
        val liveBefore = envFile(a).readBytes()
        // Crash between the envelope write and the registry write in seal(): a plausible
        // envelope with no registry entry.
        File(tmp.root, "envelopes/00112233445566778899aabbccddeeff.lwle").writeBytes(envFile(a).readBytes())
        // Garbage bytes under another unknown id.
        File(tmp.root, "envelopes/aabbccddeeff00112233445566778899.lwle").writeBytes(ByteArray(64) { 3 })
        provider()
        assertFalse(File(tmp.root, "envelopes/00112233445566778899aabbccddeeff.lwle").exists())
        assertFalse(File(tmp.root, "envelopes/aabbccddeeff00112233445566778899.lwle").exists())
        assertArrayEquals(liveBefore, envFile(a).readBytes())
        assertEquals(spec, words(unlock(provider(), a)))
    }

    // ---------------------------------------------------------------- M-06: revert needs PIN proof; .prev expires

    @Test fun wrongPinOnADamagedHardwareLayerDoesNotRevertToTheWeakerKdf() {
        val id = unconfirmedPinOnly()
        val prev = prevFile(id).readBytes()
        val f = envFile(id)
        val damaged = f.readBytes().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 0x40).toByte() }
        f.writeBytes(damaged)
        val p = provider()
        assertTrue(unlock(p, id, "000001") is UnlockResult.Failed)
        assertArrayEquals("a wrong PIN must not trigger a downgrade", damaged, envFile(id).readBytes())
        assertArrayEquals(prev, prevFile(id).readBytes())
        assertFalse(blockFile().exists())
        // The right PIN proves the v2 file is the damaged side: the revert happens, then it opens.
        assertTrue(unlock(p, id) is UnlockResult.Failed)
        assertArrayEquals(prev, envFile(id).readBytes())
        assertEquals(spec, words(unlock(p, id)))
    }

    @Test fun staleUnconfirmedPreviousCopyIsDroppedAtStartup() {
        val id = unconfirmedPinOnly()
        val v2 = envFile(id).readBytes()
        prevFile(id).setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000)
        provider()
        assertFalse("a .prev older than the TTL must not linger", prevFile(id).exists())
        assertArrayEquals(v2, envFile(id).readBytes())
        assertEquals(spec, words(unlock(provider(), id)))
    }

    // ---------------------------------------------------------------- M-07: shred is verified and honest

    @Test fun shredVerifiesTheOverwriteAndReportsFailure() {
        val p = provider()
        val f = File(tmp.root, "victim.bin")
        f.writeBytes(ByteArray(100) { 7 })
        assertTrue(p.shred(f))
        assertFalse(f.exists())
        assertTrue("shredding a missing file is a no-op success", p.shred(File(tmp.root, "nope.bin")))
        // A directory cannot be overwritten: the failure is reported instead of silently "deleted".
        val dir = File(tmp.root, "subdir").also { it.mkdirs() }
        assertFalse(p.shred(dir))
        assertTrue(dir.exists())
    }

    // ---------------------------------------------------------------- M-08: quarantined removal needs a PIN session

    private fun quarantinedPlusActive(p: LocalSecureProvider): Pair<String, String> {
        val a = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "A", newPin = pin.toCharArray())
        }.id
        kek.invalidateAll()
        assertEquals(CustodyException.Reason.KEY_INVALIDATED, reason { p.beginUnlock(a) })
        assertEquals(WalletState.QUARANTINED, p.wallets().single().state)
        // Restore by phrase into a brand-new vault: the quarantined entry stays listed.
        val b = PendingMaterial.generate(12).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "B", newPin = pin.toCharArray())
        }
        return a to b.id
    }

    @Test fun removeQuarantinedNeedsAPinSessionWhileAnActiveWalletExists() {
        val p = provider()
        val (quarantined, active) = quarantinedPlusActive(p)
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.removeQuarantined(null, quarantined) })
        // A biometric-only session cannot vouch for the PIN either.
        val bioOnly = (unlock(p, active) as UnlockResult.Success).session
        val field = UnlockedWallet::class.java.getDeclaredField("pinKey").apply { isAccessible = true }
        (field.get(bioOnly) as AutoCloseable?)?.close(); field.set(bioOnly, null)
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.removeQuarantined(bioOnly, quarantined) })
        bioOnly.close()
        assertEquals(2, p.wallets().size)
        // A live PIN session for the active wallet authorizes the removal.
        val session = (unlock(p, active) as UnlockResult.Success).session
        session.use { p.removeQuarantined(it, quarantined) }
        assertEquals(listOf(active), p.wallets().map { it.id })
        assertFalse(envFile(quarantined).exists())
    }

    @Test fun removeQuarantinedWithoutAnyActiveWalletNeedsNoSession() {
        val p = provider()
        val id = create(AuthMode.PIN_ONLY)
        kek.invalidateAll()
        assertEquals(CustodyException.Reason.KEY_INVALIDATED, reason { p.beginUnlock(id) })
        p.removeQuarantined(null, id)
        assertTrue(p.wallets().isEmpty())
        assertFalse(envFile(id).exists())
        // The empty vault was torn down with it (M-05): no KEK left behind.
        assertTrue(kek.keys.isEmpty())
    }

    // ---------------------------------------------------------------- M-11: transient failure must not revert

    @Test fun transientKeystoreFailureDuringVerificationKeepsV2AndPreviousCopy() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val p = provider()
        val r = unlock(p, id) as UnlockResult.Success
        val ticket = r.migration!!
        kek.invalidateAll() // the verification decryptor now fails with INVALIDATED (transient here)
        kek.biometricsPresented = 1
        assertFalse(p.completeKdfMigration(ticket, r.session))
        assertEquals(2, version(id))
        assertTrue("the previous copy is kept for the next retry", prevFile(id).exists())
        assertFalse("no strike is consumed by a transient failure", blockFile().exists())
        assertArrayEquals(
            "the session must stay on the v2 header: the disk is v2",
            EnvelopeCodec.parse(envFile(id).readBytes()).header(), r.session.header,
        )
        r.session.close()
    }

    @Test fun badTagWithAFailedRevertKeepsTheSessionOnV2() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val p = LocalSecureProvider(tmp.root, kek, clock, upgradeHook = {
            if (it == UpgradeStep.PROMOTED) {
                kek.failFinishWithBadTagOnce = true
                prevFile(id).writeBytes(ByteArray(10) { 9 }) // the previous copy is unreadable: revert cannot run
            }
        })
        val r = unlock(p, id) as UnlockResult.Success
        kek.biometricsPresented = 1
        assertFalse(p.completeKdfMigration(r.migration!!, r.session))
        assertEquals(2, version(id))
        assertArrayEquals(
            "the revert failed, so the session must not allege the old header",
            EnvelopeCodec.parse(envFile(id).readBytes()).header(), r.session.header,
        )
        assertFalse("a failed revert consumes no strike", blockFile().exists())
        assertTrue("a failed revert destroys nothing", prevFile(id).exists())
        r.session.close()
    }

    // ---------------------------------------------------------------- L-13: recovery is retried at unlock time

    @Test fun unlockRetriesInterruptedUpgradeRecoveryWithoutARestart() {
        val id = unconfirmedPinOnly()
        val p = provider()
        val prev = prevFile(id).readBytes()
        envFile(id).writeBytes(ByteArray(40) { 7 })
        // No new provider: the same instance must recover on unlock.
        assertEquals(spec, words(unlock(p, id)))
        assertArrayEquals(prev, envFile(id).readBytes())
        assertFalse(prevFile(id).exists())
    }

    // ---------------------------------------------------------------- L-14: revert refuses a foreign previous copy

    @Test fun recoveryRefusesAPreviousCopyBoundToAnotherVault() {
        val id = unconfirmedPinOnly()
        val prev = prevFile(id).readBytes()
        // Same material id, different vault id (v1 header: vaultId at bytes 6..22).
        val foreign = prev.copyOf().also { it[6] = (it[6].toInt() xor 0x01).toByte() }
        prevFile(id).writeBytes(foreign)
        val damaged = ByteArray(40) { 7 }
        envFile(id).writeBytes(damaged)
        val p = provider()
        assertArrayEquals("the foreign copy must not be promoted", damaged, envFile(id).readBytes())
        assertFalse("the foreign copy is shredded, not kept", prevFile(id).exists())
        assertEquals(CustodyException.Reason.CORRUPTED, reason { p.beginUnlock(id) })
    }

    // ---------------------------------------------------------------- M-05: deleting one wallet keeps the KEK

    @Test fun deletingOneWalletKeepsTheVaultKeyForTheOther() {
        val p = provider()
        val a = create(AuthMode.PIN_ONLY)
        val v = (unlock(p, a.id) as UnlockResult.Success).session.use { it.pinVerification() }
        val b = PendingMaterial.generate(12).use { m ->
            val t = p.beginSealExisting(); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "B", verification = v)
        }
        (unlock(p, a.id) as UnlockResult.Success).session.use { p.removeWallet(it) }
        assertTrue(kek.keys.isNotEmpty())
        assertTrue(p.hasVault())
        (unlock(p, b.id) as UnlockResult.Success).session.close()
    }
}
