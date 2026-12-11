package com.lockwallet.custody.local

import com.lockwallet.core.crypto.lwrp.BackupPasswordPolicy
import com.lockwallet.core.crypto.lwrp.BackupPasswordVerdict
import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.data.backup.EncryptedBackupBlob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Deterministic fuzzing (fixed seeds) of the custody-side cloud recovery gates. Prints exact sample counts. */
class CloudRecoveryFuzzTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private fun report(target: String, n: Int) = println("FUZZ custody:local $target samples=$n")

    private fun shaped(r: Random): ByteArray {
        val sizes = CloudRecovery.validPackageSizes.toList()
        val b = r.nextBytes(sizes[r.nextInt(sizes.size)])
        EncryptedBackupBlob.MAGIC.copyInto(b); b[4] = 0x02
        return b
    }

    private fun mutate(r: Random, b: ByteArray): ByteArray = when (r.nextInt(6)) {
        0 -> b
        1 -> b.copyOf(r.nextInt(0, 400))
        2 -> b.also { val p = r.nextInt(0, 5); it[p] = (it[p].toInt() xor (1 shl r.nextInt(8))).toByte() }
        3 -> b.also { "LWLE".toByteArray().copyInto(it) }
        4 -> b.also { it[4] = 0x01 }
        else -> r.nextBytes(r.nextInt(0, 300))
    }

    @Test fun custodyShapeGateAgreesWithTheTransportGate() {
        val r = Random(0xC0_0001)
        var n = 0
        repeat(10_000) {
            val f = mutate(r, shaped(r))
            assertEquals(EncryptedBackupBlob.looksLikeLwrpV2(f), CloudRecovery.isCloudShape(f))
            n++
        }
        assertEquals(10_000, n); report("CloudRecovery.isCloudShape~EncryptedBackupBlob", n)
    }

    @Test fun nonCloudShapesAreRefusedBeforeAnyKeyDerivation() {
        val r = Random(0xC0_0002)
        val p = LocalSecureProvider(tmp.root, kek, FakeClock())
        var n = 0
        val t0 = System.nanoTime()
        repeat(5_000) {
            var f = mutate(r, shaped(r))
            if (CloudRecovery.isCloudShape(f)) f = f.copyOf(f.size + 1)
            try { p.openCloudRecovery(f, "abandon ability able about above absent absorb abstract".toCharArray()); throw AssertionError("opened") }
            catch (e: RecoveryException) { assertEquals(RecoveryException.Reason.NOT_A_PACKAGE, e.reason) }
            n++
        }
        // 5,000 refusals far below the cost of a single 64 MiB Argon2id derivation each: proves no KDF ran.
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 20_000)
        assertEquals(5_000, n); report("openCloudRecovery.nonCloudShapes", n)
    }

    @Test fun cloudPasswordVerdictMirrorsTheCorePolicy() {
        val r = Random(0xC0_0003)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJ0123456789 -_!@çé中😀\u0000\u200b"
        var n = 0
        repeat(5_000) {
            val pw = CharArray(r.nextInt(0, 90)) { alphabet[r.nextInt(alphabet.length)] }
            val core = BackupPasswordPolicy.evaluate(pw)
            val app = CloudBackupPasswords.evaluate(pw)
            assertEquals(core == BackupPasswordVerdict.GENERATED || core == BackupPasswordVerdict.CUSTOM_STRONG, app.accepted)
            assertEquals(core.name, app.name)
            n++
        }
        assertEquals(5_000, n); report("CloudBackupPasswords.evaluate", n)
    }

    @Test fun bitFlippedRealPackagesNeverOpen() {
        val p = LocalSecureProvider(tmp.root, kek, FakeClock())
        val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString
        val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
        val w = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC); kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }
        val pw = "abandon ability able about above absent absorb abstract"
        val t = p.beginUnlock(w.id); kek.biometricsPresented = 1
        val bytes = (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session.use { it.exportCloudBackup(pw.toCharArray()).bytes() }
        val r = Random(0xC0_0004)
        var n = 0
        // Each sample costs one real Argon2id (64 MiB) derivation, so this target is small by design.
        for (region in listOf(6, 21, 34, 45, 46, 60, 100, bytes.size - 1)) {
            val f = bytes.copyOf(); f[region] = (f[region].toInt() xor (1 shl r.nextInt(8))).toByte()
            assertTrue(CloudRecovery.isCloudShape(f))
            assertFalse(p.verifyCloudBackup(f, pw.toCharArray(), w.address))
            n++
        }
        assertEquals(8, n); report("openCloudRecovery.bitFlippedReal", n)
    }
}
