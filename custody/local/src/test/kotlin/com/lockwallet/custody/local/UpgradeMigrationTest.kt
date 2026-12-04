package com.lockwallet.custody.local

import com.lockwallet.core.crypto.Argon2Params
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.envelope.EnvelopeCrypto
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.Pin
import com.lockwallet.custody.local.storage.AtomicFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.util.Properties

/**
 * ADR 0024: the automatic LWLE v1 → v2 upgrade of an existing installation. Covers real 5.10.0-format data,
 * a simulated process death at every durable step, wrong PIN, damaged files, and what is left on disk.
 */
class UpgradeMigrationTest {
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

    private fun provider(killer: Killer? = null, root: File = tmp.root) = LocalSecureProvider(
        root, kek, clock,
        atomic = AtomicFiles { killer?.step() },
        upgradeHook = { killer?.step() },
    )

    private fun envFile(id: String, root: File = tmp.root) = File(root, "envelopes/$id.lwle")
    private fun prevFile(id: String, root: File = tmp.root) = File(root, "envelopes/$id.lwle.prev")

    private fun create(mode: AuthMode, phrase: String = spec): String {
        val p = provider()
        return PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            val t = p.beginNewVault(mode)
            kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray()).id
        }
    }

    private fun legacyWallet(mode: AuthMode, profile: Int = com.lockwallet.custody.local.envelope.LocalEnvelope.KDF_OWASP_V1): String {
        val id = create(mode)
        LegacyV1.downgrade(tmp.root, kek, id, pin, spec, profile)
        assertEquals(1, EnvelopeCodec.parse(envFile(id).readBytes()).version)
        return id
    }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin, root: File = tmp.root): UnlockResult {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    private fun words(r: UnlockResult): String = (r as UnlockResult.Success).session.use { s -> s.words().joinToString(" ") { String(it) } }

    private fun upgrade(p: LocalSecureProvider, id: String): Boolean {
        val r = unlock(p, id) as UnlockResult.Success
        val ticket = r.migration ?: run { r.session.close(); return false }
        kek.biometricsPresented = 1
        return p.completeKdfMigration(ticket, r.session).also { r.session.close() }
    }

    private fun version(id: String) = EnvelopeCodec.parse(envFile(id).readBytes()).version

    // ---------------------------------------------------------------- basic flow

    @Test fun pinOnlyUpgradeIsConfirmedImmediatelyAndLeavesNoPreviousCopy() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val steps = mutableListOf<UpgradeStep>()
        val p = LocalSecureProvider(tmp.root, kek, clock, upgradeHook = { steps += it })
        assertTrue(upgrade(p, id))
        assertEquals(listOf(UpgradeStep.PREVIOUS_SAVED, UpgradeStep.PROMOTED, UpgradeStep.HARDWARE_VERIFIED, UpgradeStep.PREVIOUS_DISCARDED), steps)
        assertEquals(2, version(id))
        assertFalse(prevFile(id).exists())
        assertEquals(0, p.legacyKdfWalletCount())
        assertEquals(spec, words(unlock(provider(), id)))
        // Nothing further to upgrade: no ticket is offered again.
        assertNull((unlock(provider(), id) as UnlockResult.Success).also { it.session.close() }.migration)
    }

    @Test fun biometricUpgradeKeepsThePreviousCopyUntilTheNextFullUnlock() {
        val id = legacyWallet(AuthMode.PIN_AND_BIOMETRIC)
        val original = envFile(id).readBytes()
        val p = provider()
        assertTrue(upgrade(p, id))
        assertEquals(2, version(id))
        assertArrayEquals("previous ciphertext kept verbatim", original, prevFile(id).readBytes())
        // The next successful PIN + biometric unlock proves the hardware layer and discards the old copy.
        assertEquals(spec, words(unlock(provider(), id)))
        assertFalse(prevFile(id).exists())
        assertEquals(spec, words(unlock(provider(), id)))
    }

    @Test fun upgradeAlsoAcceptsAnEnvelopeAlreadyAtTheStrongCost() {
        val id = legacyWallet(AuthMode.PIN_ONLY, com.lockwallet.custody.local.envelope.LocalEnvelope.KDF_STRONG_V2)
        assertTrue(upgrade(provider(), id))
        assertEquals(2, version(id))
        assertEquals(spec, words(unlock(provider(), id)))
    }

    @Test fun upgradeRewritesTheCiphertextEntirelyWithFreshRandomness() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val before = EnvelopeCodec.parse(envFile(id).readBytes())
        assertTrue(upgrade(provider(), id))
        val after = EnvelopeCodec.parse(envFile(id).readBytes())
        assertFalse(before.seedNonce().contentEquals(after.seedNonce()))
        assertFalse(before.hwIv().contentEquals(after.hwIv()))
        assertFalse(before.seedCt().contentEquals(after.seedCt()))
        assertArrayEquals(before.expectedPubkey(), after.expectedPubkey())
        assertArrayEquals(before.materialId(), after.materialId())
    }

    // ---------------------------------------------------------------- process death at every durable step

    private fun sweep(mode: AuthMode) {
        var step = 1
        var crashes = 0
        while (true) {
            val root = tmp.newFolder()
            val k = FakeKekStore()
            // A fresh universe per crash point.
            val p0 = LocalSecureProvider(root, k, clock)
            val id = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
                val t = p0.beginNewVault(mode); k.biometricsPresented = 1
                p0.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray()).id
            }
            LegacyV1.downgrade(root, k, id, pin, spec)
            val killer = Killer().also { it.armAt = step }
            val p = LocalSecureProvider(root, k, clock, atomic = AtomicFiles { killer.step() }, upgradeHook = { killer.step() })
            val t = p.beginUnlock(id); k.biometricsPresented = 1
            val r = p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success
            val ticket = checkNotNull(r.migration)
            killer.armed = true
            k.biometricsPresented = 1
            val died = try { p.completeKdfMigration(ticket, r.session); false } catch (_: Crash) { true }
            r.session.close()
            if (!died) { assertTrue("sweep must have crossed several steps", crashes >= 6); return }
            crashes++

            // "Restart": a new provider must find a readable wallet, whatever the moment of death was.
            val q = LocalSecureProvider(root, k, clock)
            val t2 = q.beginUnlock(id); k.biometricsPresented = 1
            val r2 = q.completeUnlock(t2, pin.toCharArray()) as UnlockResult.Success
            assertEquals("step $step", spec, r2.session.use { s -> s.words().joinToString(" ") { String(it) } }.also { r2.migration?.let { m ->
                // Converges: an interrupted upgrade is simply retried.
                k.biometricsPresented = 1
                assertTrue("retry at step $step", q.completeKdfMigration(m, r2.session))
            } })
            // Converged state: v2 active; when confirmation is pending, one more unlock settles it.
            val t3 = q.beginUnlock(id); k.biometricsPresented = 1
            (q.completeUnlock(t3, pin.toCharArray()) as UnlockResult.Success).let { x -> assertNull(x.migration); x.session.close() }
            assertEquals("step $step", 2, EnvelopeCodec.parse(envFile(id, root).readBytes()).version)
            assertFalse("step $step", prevFile(id, root).exists())
            assertEquals(emptyList<String>(), root.resolve("envelopes").list()!!.filter { it.endsWith(".tmp") || it.contains(".tmp") })
            step++
        }
    }

    @Test fun processDeathAtEveryStepOfAPinOnlyUpgradeKeepsTheWalletReadable() = sweep(AuthMode.PIN_ONLY)
    @Test fun processDeathAtEveryStepOfABiometricUpgradeKeepsTheWalletReadable() = sweep(AuthMode.PIN_AND_BIOMETRIC)

    // ---------------------------------------------------------------- unconfirmed v2 files: wrong PIN, damage, revert

    /** Leaves a PIN_ONLY wallet whose v2 file is promoted but not yet confirmed (death right after promotion). */
    private fun unconfirmedPinOnly(): String {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val killer = Killer()
        killer.armed = true; killer.armAt = Int.MAX_VALUE
        val p = LocalSecureProvider(tmp.root, kek, clock, upgradeHook = { if (it == UpgradeStep.PROMOTED) throw Crash() })
        val r = unlock(p, id) as UnlockResult.Success
        runCatching { p.completeKdfMigration(r.migration!!, r.session) }.also { assertTrue(it.exceptionOrNull() is Crash) }
        r.session.close()
        assertEquals(2, version(id)); assertTrue(prevFile(id).exists())
        return id
    }

    @Test fun wrongPinOnAnUnconfirmedUpgradeNeitherRevertsNorWipesAnything() {
        val id = unconfirmedPinOnly()
        val v2 = envFile(id).readBytes(); val prev = prevFile(id).readBytes()
        val p = provider()
        val bad = unlock(p, id, "000001")
        assertTrue(bad is UnlockResult.Failed)
        assertArrayEquals(v2, envFile(id).readBytes())
        assertArrayEquals(prev, prevFile(id).readBytes())
        assertFalse(File(tmp.root, "envelopes/upgrade.blocked").exists())
        // The right PIN still works and confirms.
        assertEquals(spec, words(unlock(p, id)))
        assertFalse(prevFile(id).exists())
    }

    @Test fun aV2FileThatTheRightPinCannotOpenIsRevertedToTheOldCiphertext() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val p = provider()
        val r = unlock(p, id) as UnlockResult.Success
        val ticket = r.migration!!
        val original = ticket.originalEnvelope.copyOf()
        // Craft a v2 file whose PIN layer was built from a different master key (a damaged-file stand-in).
        val wrong = Pin.encode("111111".toCharArray()).use { EnvelopeCrypto.derivePinMaster(it, ticket.envelope.pinSalt(), Argon2Params.STRONG) }
        val broken = EnvelopeCrypto.upgradeToV2(ticket.envelope, ticket.material, wrong, kek.encryptor(ticket.envelope.aliasId()), SecureRandom())
        wrong.close(); ticket.close(); r.session.close()
        prevFile(id).writeBytes(original)
        envFile(id).writeBytes(broken.encode())

        val q = provider()
        assertTrue("first attempt reports a failure", unlock(q, id) is UnlockResult.Failed)
        assertArrayEquals("old ciphertext restored byte for byte", original, envFile(id).readBytes())
        assertFalse(prevFile(id).exists())
        assertEquals("1", File(tmp.root, "envelopes/upgrade.blocked").readText().trim())
        // The wallet opens again with the same PIN (and the failed attempt is not a wrong-PIN lockout).
        assertEquals(spec, words(unlock(q, id)))
    }

    @Test fun aDamagedHardwareLayerOnAnUnconfirmedUpgradeRevertsToTheOldCiphertext() {
        val id = unconfirmedPinOnly()
        val prev = prevFile(id).readBytes()
        val f = envFile(id); val b = f.readBytes()
        b[b.size - 3] = (b[b.size - 3].toInt() xor 0x40).toByte(); f.writeBytes(b)
        val p = provider()
        assertTrue(unlock(p, id) is UnlockResult.Failed)
        assertArrayEquals(prev, envFile(id).readBytes())
        assertFalse(prevFile(id).exists())
        assertEquals(spec, words(unlock(p, id)))
    }

    @Test fun upgradesPauseAfterTwoRevertsSoThereIsNeverAPromptLoop() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        File(tmp.root, "envelopes").mkdirs()
        File(tmp.root, "envelopes/upgrade.blocked").writeText("2")
        val r = unlock(provider(), id) as UnlockResult.Success
        assertNull(r.migration)
        r.session.close()
        assertEquals(1, version(id))
        assertEquals(1, provider().legacyKdfWalletCount())
    }

    @Test fun aV2FileWithoutAnyPreviousCopyIsNeverRevertedOrTouchedByFailures() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        assertTrue(upgrade(provider(), id))
        val before = envFile(id).readBytes()
        val b = before.copyOf(); b[b.size - 3] = (b[b.size - 3].toInt() xor 1).toByte(); envFile(id).writeBytes(b)
        assertTrue(unlock(provider(), id) is UnlockResult.Failed)
        assertArrayEquals(b, envFile(id).readBytes())
    }

    // ---------------------------------------------------------------- startup reconciliation and wipe behaviour

    @Test fun startupDiscardsAStalePreviousCopyWhenTheActiveFileIsStillLegacy() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        val orig = envFile(id).readBytes()
        prevFile(id).writeBytes(orig)
        provider()
        assertFalse(prevFile(id).exists())
        assertArrayEquals(orig, envFile(id).readBytes())
    }

    @Test fun startupRestoresTheOldCopyWhenTheActiveFileIsUnreadable() {
        val id = unconfirmedPinOnly()
        val prev = prevFile(id).readBytes()
        envFile(id).writeBytes(ByteArray(40) { 7 })
        val p = provider()
        assertArrayEquals(prev, envFile(id).readBytes())
        assertFalse(prevFile(id).exists())
        assertEquals(spec, words(unlock(p, id)))
    }

    @Test fun startupRemovesOrphanedAndUnreadablePreviousCopies() {
        val id = legacyWallet(AuthMode.PIN_ONLY)
        File(tmp.root, "envelopes/00112233445566778899aabbccddeeff.lwle.prev").writeBytes(ByteArray(252) { 1 })
        prevFile(id).writeBytes(ByteArray(10))
        provider()
        assertEquals(emptyList<String>(), File(tmp.root, "envelopes").list()!!.filter { it.endsWith(".prev") })
    }

    @Test fun startupRecoveryIsIdempotent() {
        val id = unconfirmedPinOnly()
        provider(); val a = envFile(id).readBytes(); val b = prevFile(id).readBytes()
        provider(); provider()
        assertArrayEquals(a, envFile(id).readBytes()); assertArrayEquals(b, prevFile(id).readBytes())
    }

    @Test fun removingAWalletAlsoRemovesItsPreviousCopy() {
        val id = unconfirmedPinOnly()
        val p = provider()
        val r = unlock(p, id) as UnlockResult.Success // confirms and removes prev; rebuild the situation by hand
        r.session.close()
        prevFile(id).writeBytes(ByteArray(252))
        val r2 = unlock(p, id) as UnlockResult.Success
        r2.session.use { p.removeWallet(it) }
        assertFalse(envFile(id).exists()); assertFalse(prevFile(id).exists())
    }

    // ---------------------------------------------------------------- real 5.10.0 installations

    private class Restored(val root: File, val pin: String, val ids: List<String>, val phrases: List<String>, val mode: AuthMode)

    private fun restore(name: String): Restored {
        val src = File(checkNotNull(UpgradeMigrationTest::class.java.getResource("/r5/$name")).toURI())
        val root = tmp.newFolder()
        src.copyRecursively(root, overwrite = true)
        val props = Properties().also { pr -> File(root, "manifest.properties").inputStream().use(pr::load) }
        File(root, "manifest.properties").delete()
        val alias = props.getProperty("aliasId").hex()
        val mode = checkNotNull(AuthMode.ofId(props.getProperty("authMode").toInt()))
        kek.put(alias, props.getProperty("kek").hex(), mode)
        kek.createAttemptMacKey(alias)
        val p = LocalSecureProvider(root, kek, clock)
        p.attempts.recordSuccess()
        val ids = props.getProperty("wallets").split(',')
        val phrases = ids.indices.map { props.getProperty("phrase$it") }
        return Restored(root, props.getProperty("pin"), ids, phrases, mode)
    }

    @Test fun realFiveTenPinAndBiometricInstallationUpgradesEveryWalletAndKeepsItsPhrases() {
        val r = restore("v5100-pinbio-2w")
        assertEquals(2, r.ids.size)
        for (id in r.ids) assertEquals(1, EnvelopeCodec.parse(envFile(id, r.root).readBytes()).version)
        val p = LocalSecureProvider(r.root, kek, clock)
        assertEquals(2, p.legacyKdfWalletCount())
        r.ids.forEachIndexed { i, id ->
            val t = p.beginUnlock(id); kek.biometricsPresented = 1
            val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
            assertEquals(r.phrases[i], u.session.words().joinToString(" ") { String(it) })
            kek.biometricsPresented = 1
            assertTrue(p.completeKdfMigration(checkNotNull(u.migration), u.session))
            u.session.close()
            assertEquals(2, EnvelopeCodec.parse(envFile(id, r.root).readBytes()).version)
            assertTrue("previous kept until next unlock", prevFile(id, r.root).exists())
        }
        assertEquals(0, p.legacyKdfWalletCount())
        // Fresh process: everything opens through the v2 path and the previous copies disappear.
        val q = LocalSecureProvider(r.root, kek, clock)
        r.ids.forEachIndexed { i, id ->
            val t = q.beginUnlock(id); kek.biometricsPresented = 1
            val u = q.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
            assertEquals(r.phrases[i], u.session.use { s -> s.words().joinToString(" ") { String(it) } })
            assertNull(u.migration)
            assertFalse(prevFile(id, r.root).exists())
        }
    }

    @Test fun realFiveTenPinOnlyInstallationUpgradesAndSurvivesRestart() {
        val r = restore("v5100-pinonly-1w")
        val id = r.ids.single()
        val p = LocalSecureProvider(r.root, kek, clock)
        val t = p.beginUnlock(id)
        val u = p.completeUnlock(t, r.pin.toCharArray()) as UnlockResult.Success
        assertEquals(r.phrases[0], u.session.words().joinToString(" ") { String(it) })
        assertTrue(p.completeKdfMigration(checkNotNull(u.migration), u.session))
        u.session.close()
        assertFalse(prevFile(id, r.root).exists())
        val q = LocalSecureProvider(r.root, kek, clock)
        val u2 = q.completeUnlock(q.beginUnlock(id), r.pin.toCharArray()) as UnlockResult.Success
        assertEquals(r.phrases[0], u2.session.use { s -> s.words().joinToString(" ") { String(it) } })
    }

    @Test fun realFiveTenInstallationWithAWrongPinStaysUntouchedAndCounts() {
        val r = restore("v5100-pinonly-1w")
        val id = r.ids.single()
        val before = envFile(id, r.root).readBytes()
        val p = LocalSecureProvider(r.root, kek, clock)
        val res = p.completeUnlock(p.beginUnlock(id), "000001".toCharArray())
        assertEquals(4, (res as UnlockResult.Failed).attemptsBeforeLockout)
        assertArrayEquals(before, envFile(id, r.root).readBytes())
        assertNotNull(p.wallets().singleOrNull())
    }
}
