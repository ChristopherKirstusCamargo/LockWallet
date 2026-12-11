package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.data.backup.EncryptedBackupBlob
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)
    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString
    private val generated = "abandon ability able about above absent absorb abstract"

    private fun createFirst(p: LocalSecureProvider) = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
        val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC)
        kek.biometricsPresented = 1
        p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
    }

    private fun session(p: LocalSecureProvider, id: String): UnlockedWallet {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session
    }

    @Test fun pendingWalletExportMatchesTheSealedWalletAndRefusesWrongAccountsOrWeakPasswords() {
        val p = provider()
        val pending = PendingMaterial.fromPhrase(spec.toCharArray())
        val account = pending.discover(1)[0]
        val pkg = pending.exportCloudBackup(account, generated.toCharArray())
        val bytes = pkg.bytes()
        assertEquals(126, bytes.size)
        assertEquals(0x02, bytes[4].toInt())
        assertEquals(account.address, pkg.address)
        assertTrue(CloudRecovery.isCloudShape(bytes))
        assertTrue(p.verifyCloudBackup(bytes, generated.toCharArray(), account.address))
        // Same wallet as the one the vault seals: opening it yields the same address and the original words.
        p.openCloudRecovery(bytes, generated.toCharArray()).use { prev ->
            assertEquals(account.address, prev.address)
            assertFalse(prev.alreadyInVault)
            val words = prev.material.words(); val original = pending.words()
            assertTrue(words.indices.all { words[it].contentEquals(original[it]) })
            (words + original).forEach { it.fill('\u0000') }
        }
        val other = pending.discover(2)[1]
        val foreign = com.lockwallet.custody.local.material.DiscoveredAccount(account.profile, account.index, other.address)
        assertTrue(runCatching { pending.exportCloudBackup(foreign, generated.toCharArray()) }.exceptionOrNull() is CustodyException)
        val weak = runCatching { pending.exportCloudBackup(account, "1234567890123456".toCharArray()) }.exceptionOrNull()
        assertTrue(weak is CloudBackupPasswordException)
        assertTrue(p.wallets().isEmpty()) // nothing persisted
        pending.close()
    }

    @Test fun transportShapeGuardMatchesCoreCrypto() {
        assertEquals(CloudRecovery.validPackageSizes, EncryptedBackupBlob.VALID_SIZES)
        assertEquals(CloudRecovery.validPackageSizes.max(), EncryptedBackupBlob.MAX_SIZE)
    }

    @Test fun exportIsLwrpV2AcceptedByTransportAndRoundTripsWithoutPersisting() {
        val p = provider()
        val w = createFirst(p)
        val pkg = session(p, w.id).use { it.exportCloudBackup(generated.toCharArray()) }
        val bytes = pkg.bytes()
        assertEquals(126, bytes.size)
        assertEquals(0x02, bytes[4].toInt())
        assertEquals(w.address, pkg.address)
        assertTrue(Regex("""^[0-9A-F]{4}(-[0-9A-F]{4}){3}$""").matches(pkg.fingerprint))
        // The transport accepts exactly these bytes and nothing about the wallet name is inside them.
        assertArrayEquals(bytes, EncryptedBackupBlob.of(bytes).bytes())
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Principal"))
        assertTrue(p.verifyCloudBackup(bytes, generated.toCharArray(), w.address))
        assertFalse(p.verifyCloudBackup(bytes, "abandon ability able about above absent absorb absurd".toCharArray(), w.address))

        val before = p.wallets().map { it.id to it.state }
        p.openCloudRecovery(bytes, generated.toCharArray()).use { prev ->
            assertEquals(w.address, prev.address)
            assertTrue(prev.alreadyInVault)
            assertEquals(pkg.fingerprint, prev.fingerprint)
            assertEquals(spec, prev.material.words().joinToString(" ") { String(it) })
        }
        assertEquals(before, p.wallets().map { it.id to it.state })
        // Persisting it again through the normal seal path is refused: an existing wallet is never overwritten.
        p.openCloudRecovery(bytes, generated.toCharArray()).use { prev ->
            val v = session(p, w.id).use { it.pinVerification() }
            val t = p.beginSealExisting()
            kek.biometricsPresented = 1
            val r = runCatching { p.seal(t, prev.material, prev.material.suggested!!, "Outra", verification = v) }
            assertEquals(CustodyException.Reason.DUPLICATE_WALLET, (r.exceptionOrNull() as? CustodyException)?.reason)
        }
        assertEquals(before, p.wallets().map { it.id to it.state })
    }

    @Test fun weakPasswordsAreRefusedBeforeAnyKdf() {
        val p = provider()
        val w = createFirst(p)
        session(p, w.id).use { s ->
            for ((pw, verdict) in listOf(
                "12345678901234567890" to CloudPasswordVerdict.ONLY_DIGITS,
                "Password1234567890!!" to CloudPasswordVerdict.PREDICTABLE,
                "short" to CloudPasswordVerdict.TOO_SHORT,
                "abcabcabcabcabcabcabcabc" to CloudPasswordVerdict.TOO_FEW_DISTINCT,
            )) {
                val e = runCatching { s.exportCloudBackup(pw.toCharArray()) }.exceptionOrNull()
                assertEquals(pw, verdict, (e as CloudBackupPasswordException).verdict)
            }
        }
    }

    @Test fun generatorIsAcceptedAsGenerated() {
        repeat(50) {
            val pw = CloudBackupPasswords.generate()
            try { assertEquals(CloudPasswordVerdict.GENERATED, CloudBackupPasswords.evaluate(pw)) } finally { pw.fill('\u0000') }
        }
    }

    @Test fun cloudRestoreRefusesV1DowngradeAndForeignFilesBeforeKdf() {
        val p = provider()
        val w = createFirst(p)
        val v2 = session(p, w.id).use { it.exportCloudBackup(generated.toCharArray()).bytes() }
        fun reason(b: ByteArray) = (runCatching { p.openCloudRecovery(b, generated.toCharArray()) }.exceptionOrNull() as RecoveryException).reason
        assertEquals(RecoveryException.Reason.NOT_A_PACKAGE, reason(v2.copyOf().also { it[4] = 0x01 }))
        assertEquals(RecoveryException.Reason.NOT_A_PACKAGE, reason(v2 + 0))
        assertEquals(RecoveryException.Reason.NOT_A_PACKAGE, reason(ByteArray(126)))
        assertEquals(RecoveryException.Reason.OPEN_FAILED, reason(v2.copyOf().also { it[100] = (it[100] + 1).toByte() }))
        assertEquals(RecoveryException.Reason.OPEN_FAILED, reason(v2.copyOf().also { it[10] = (it[10] + 1).toByte() })) // header is AAD
        assertFalse(p.verifyCloudBackup(v2.copyOf().also { it[4] = 0x01 }, generated.toCharArray(), w.address))
    }
}
