package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.custody.local.envelope.EnvelopeCodec
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.pin.PinAttemptLimiter.Companion.HOUR
import com.lockwallet.custody.local.storage.WalletState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class LocalSecureProviderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)
    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun reason(block: () -> Unit) = (runCatching(block).exceptionOrNull() as CustodyException).reason

    private fun createFirst(p: LocalSecureProvider, mode: AuthMode = AuthMode.PIN_AND_BIOMETRIC, phrase: String = spec) =
        PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            val t = p.beginNewVault(mode)
            assertEquals(mode != AuthMode.PIN_ONLY, t.needsBiometric)
            if (t.needsBiometric) assertTrue(t.cipher != null)
            kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }

    private fun unlock(p: LocalSecureProvider, id: String, pinText: String = pin): UnlockResult {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return p.completeUnlock(t, pinText.toCharArray())
    }

    @Test fun createUnlockReviewPhrase() {
        val p = provider()
        val w = createFirst(p)
        assertTrue(p.hasVault())
        assertEquals("HQjz2hMLvhqBqWx7ntNUyEbJQVTSBL6Lhv2xtUV79Pfs".length, w.address.toBase58().length)
        val r = unlock(p, w.id) as UnlockResult.Success
        r.session.use { s -> assertEquals(spec, s.words().joinToString(" ") { String(it) }) }
        // Reopen from disk with a new instance.
        (unlock(provider(), w.id) as UnlockResult.Success).session.close()
    }

    @Test fun legacyKdfIsMigratedAfterPinAndWalletReopensFromDisk() {
        val p = provider()
        val wallet = createFirst(p, AuthMode.PIN_ONLY)
        val envelopeFile = File(tmp.root, "envelopes/${wallet.id}.lwle")
        LegacyV1.downgrade(tmp.root, kek, wallet.id, pin, spec)
        assertEquals(1, com.lockwallet.custody.local.envelope.EnvelopeCodec.parse(envelopeFile.readBytes()).version)

        val unlocked = unlock(p, wallet.id) as UnlockResult.Success
        val ticket = requireNotNull(unlocked.migration)
        assertTrue("legacy KDF migration should commit", p.completeKdfMigration(ticket, unlocked.session))
        unlocked.session.close()
        val upgraded = com.lockwallet.custody.local.envelope.EnvelopeCodec.parse(envelopeFile.readBytes())
        assertEquals(2, upgraded.version)
        assertEquals(com.lockwallet.core.crypto.Argon2Params.STRONG, upgraded.kdfParams)

        // A new provider instance must reopen the migrated wallet with the same PIN and material.
        val reopened = unlock(provider(), wallet.id) as UnlockResult.Success
        reopened.session.use { session ->
            assertEquals(spec, session.words().joinToString(" ") { String(it) })
        }
        reopened.migration?.close()
    }

    @Test fun biometricIsRequiredPerUse() {
        val p = provider()
        val w = createFirst(p)
        val t = p.beginUnlock(w.id)
        kek.biometricsPresented = 0
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.completeUnlock(t, pin.toCharArray()) })
    }

    @Test fun wrongPinsLockOutAndNeverWipe() {
        val p = provider()
        val w = createFirst(p, AuthMode.PIN_ONLY)
        for (i in 1..4) assertEquals(5 - i, (unlock(p, w.id, "000001") as UnlockResult.Failed).attemptsBeforeLockout)
        val fifth = unlock(p, w.id, "000001") as UnlockResult.Failed
        assertEquals(HOUR, fifth.lockoutMs)
        // Even the right PIN is refused while locked out.
        assertEquals(HOUR, (unlock(p, w.id) as UnlockResult.LockedOut).remainingMs)
        clock.elapsed += HOUR
        assertTrue(unlock(p, w.id) is UnlockResult.Success)
        assertEquals(1, p.wallets().size)
    }

    @Test fun secondWalletUsesPinVerificationAndAnotherAccountCanBeAdded() {
        val p = provider()
        val first = createFirst(p)
        val verification = (unlock(p, first.id) as UnlockResult.Success).session.use { it.pinVerification() }
        val other = PendingMaterial.generate(24)
        val t = p.beginSealExisting()
        kek.biometricsPresented = 1
        val second = p.seal(t, other, other.discover(1)[0], "Reserva", verification = verification)
        assertEquals(2, p.wallets().size)
        // Same PIN opens both.
        (unlock(p, second.id) as UnlockResult.Success).session.use { assertEquals(24, it.words().size) }
        // Another account of the same phrase is an ordinary wallet of the same vault.
        val v2 = (unlock(p, first.id) as UnlockResult.Success).session.use { it.pinVerification() }
        PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val acct = m.discover(2).first { it.profile == AccountProfile.PRIMARY && it.index == 1 }
            val t2 = p.beginSealExisting()
            kek.biometricsPresented = 1
            p.seal(t2, m, acct, "Conta 2", verification = v2)
        }
        assertEquals(3, p.wallets().size)
        // Duplicate account is refused.
        val v3 = (unlock(p, first.id) as UnlockResult.Success).session.use { it.pinVerification() }
        PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            assertEquals(CustodyException.Reason.DUPLICATE_WALLET, reason { p.seal(p.beginSealExisting(), m, m.discover(1)[0], "x", verification = v3) })
        }
        // Sealing into an existing vault without a verification is refused.
        PendingMaterial.generate(12).use { m ->
            assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.seal(p.beginSealExisting(), m, m.discover(1)[0], "x") })
        }
    }

    @Test fun weakOrMalformedPinRefusedAtSetup() {
        val p = provider()
        PendingMaterial.generate(12).use { m ->
            assertEquals(CustodyException.Reason.WEAK_PIN, reason { p.seal(p.beginNewVault(AuthMode.PIN_ONLY), m, m.discover(1)[0], "a", newPin = "123456".toCharArray()) })
            assertEquals(CustodyException.Reason.BAD_PIN_FORMAT, reason { p.seal(p.beginNewVault(AuthMode.PIN_ONLY), m, m.discover(1)[0], "a", newPin = "４８０９１７".toCharArray()) })
        }
        assertFalse(p.hasVault())
    }

    @Test fun keyInvalidationQuarantinesAndPreservesFiles() {
        val p = provider()
        val w = createFirst(p)
        val envFile = File(tmp.root, "envelopes/${w.id}.lwle")
        val before = envFile.readBytes()
        kek.invalidateAll()
        assertEquals(CustodyException.Reason.KEY_INVALIDATED, reason { p.beginUnlock(w.id) })
        assertEquals(WalletState.QUARANTINED, p.wallets().single().state)
        assertArrayEquals(before, envFile.readBytes())
        assertFalse(p.hasVault())
        // Recovery: restore by phrase into a brand-new vault (new KEK alias), the quarantined entry stays listed.
        val restored = createFirst(p, AuthMode.PIN_ONLY)
        assertEquals(2, p.wallets().size)
        assertTrue(unlock(p, restored.id) is UnlockResult.Success)
        // M-08: removing the quarantined entry while an active wallet exists needs a live PIN
        // session for that wallet — a bare call must refuse.
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { p.removeQuarantined(null, w.id) })
        val session = (unlock(p, restored.id) as UnlockResult.Success).session
        session.use { p.removeQuarantined(it, w.id) }
        assertFalse(envFile.exists())
    }

    @Test fun missingKeyIsNeverRecreated() {
        val p = provider()
        val w = createFirst(p)
        kek.keys.clear()
        assertEquals(CustodyException.Reason.KEY_MISSING, reason { p.beginUnlock(w.id) })
        assertTrue(kek.keys.isEmpty())
        assertEquals(WalletState.QUARANTINED, p.wallets().single().state)
    }

    @Test fun tamperedEnvelopeCountsAsFailedAttempt() {
        val p = provider()
        val w = createFirst(p, AuthMode.PIN_ONLY)
        val f = File(tmp.root, "envelopes/${w.id}.lwle")
        val b = f.readBytes(); b[b.size - 5] = (b[b.size - 5].toInt() xor 1).toByte(); f.writeBytes(b)
        assertTrue(unlock(p, w.id) is UnlockResult.Failed)
        val c = f.readBytes(); c[140] = (c[140].toInt() xor 1).toByte(); c[c.size - 5] = (c[c.size - 5].toInt() xor 1).toByte(); f.writeBytes(c)
        assertTrue(unlock(p, w.id) is UnlockResult.Failed) // seed_ct flip: PIN layer OK, material tag fails
    }

    @Test fun downgradeNewerEnvelopeVersionRefusedUntouched() {
        val p = provider()
        val w = createFirst(p, AuthMode.PIN_ONLY)
        val f = File(tmp.root, "envelopes/${w.id}.lwle")
        val b = f.readBytes(); b[4] = 3; f.writeBytes(b)
        assertEquals(CustodyException.Reason.UNSUPPORTED_VERSION, reason { p.beginUnlock(w.id) })
        assertArrayEquals(b, f.readBytes())
    }

    @Test fun swappedEnvelopesAreDetected() {
        val p = provider()
        val a = createFirst(p, AuthMode.PIN_ONLY)
        val v = (unlock(p, a.id) as UnlockResult.Success).session.use { it.pinVerification() }
        val b = PendingMaterial.generate(12).use { m -> p.seal(p.beginSealExisting(), m, m.discover(1)[0], "b", verification = v) }
        val fa = File(tmp.root, "envelopes/${a.id}.lwle"); val fb = File(tmp.root, "envelopes/${b.id}.lwle")
        fa.writeBytes(fb.readBytes())
        assertEquals(CustodyException.Reason.CORRUPTED, reason { p.beginUnlock(a.id) })
    }

    @Test fun corruptedRegistryFailsClosed() {
        val p = provider()
        createFirst(p)
        val r = File(tmp.root, "registry.lwreg")
        r.writeBytes(r.readBytes().also { it[20] = (it[20] + 1).toByte() })
        assertEquals(CustodyException.Reason.CORRUPTED, reason { p.wallets() })
        r.writeText("LWREG 9\n")
        assertEquals(CustodyException.Reason.CORRUPTED, reason { p.wallets() })
    }

    @Test fun crashBetweenEnvelopeAndRegistryLeavesNoDanglingWallet() {
        val crashing = LocalSecureProvider(tmp.root, kek, clock, atomic = com.lockwallet.custody.local.storage.AtomicFiles {
            if (it == com.lockwallet.custody.local.storage.WriteStep.READ_BACK_VALIDATED && File(tmp.root, "envelopes").listFiles()?.any { f -> f.name.endsWith(".lwle") } == true) throw IllegalStateException("crash")
        })
        PendingMaterial.generate(12).use { m ->
            val t = crashing.beginNewVault(AuthMode.PIN_ONLY)
            assertTrue(runCatching { crashing.seal(t, m, m.discover(1)[0], "a", newPin = pin.toCharArray()) }.isFailure)
        }
        val p = provider()
        assertTrue(p.wallets().isEmpty())
        assertFalse(p.hasVault())
    }

    @Test fun lwrpExportVerifyImportRoundTrip() {
        val p = provider()
        val w = createFirst(p)
        val password = "lunar orbit candle mosaic velvet harbor".toCharArray()
        val file = (unlock(p, w.id) as UnlockResult.Success).session.use { it.exportLwrp(password) }
        assertEquals(126, file.size)
        assertTrue(p.verifyRecoveryPackage(file, password, w.address))
        assertFalse(p.verifyRecoveryPackage(file, "lunar orbit candle mosaic velvet harbour".toCharArray(), w.address))
        p.openRecoveryPackage(file, password).use { m ->
            assertEquals(w.address, m.suggested!!.address)
            assertEquals(spec, m.words().joinToString(" ") { String(it) })
        }
        assertEquals(RecoveryException.Reason.OPEN_FAILED,
            (runCatching { p.openRecoveryPackage(file.copyOf().also { it[60] = (it[60] + 1).toByte() }, password) }.exceptionOrNull() as RecoveryException).reason)
        assertEquals(RecoveryException.Reason.NOT_A_PACKAGE,
            (runCatching { p.openRecoveryPackage(file + 1, password) }.exceptionOrNull() as RecoveryException).reason)
        assertEquals(RecoveryException.Reason.PASSWORD_TOO_SHORT,
            (runCatching { p.openRecoveryPackage(file, "short".toCharArray()) }.exceptionOrNull() as RecoveryException).reason)
    }

    @Test fun keypairWalletAndRename() {
        val p = provider()
        val enc = Fixtures.json("lwrp-v1-encrypted.json").getAsJsonArray("cases").map { it.asJsonObject }.first { it["kind"].asInt == 2 }
        val json = enc["material_hex"].asString.hex().joinToString(",", "[", "]") { (it.toInt() and 0xff).toString() }
        val w = PendingMaterial.fromKeypairJson(json.toCharArray()).use { m ->
            p.seal(p.beginNewVault(AuthMode.PIN_ONLY), m, m.discover()[0], "Importada", newPin = pin.toCharArray())
        }
        assertFalse(w.isMnemonic)
        assertEquals(AccountProfile.NONE, w.profile)
        p.rename(w.id, "  Nova  ")
        assertEquals("Nova", p.wallets().single().name)
        assertEquals(CustodyException.Reason.BAD_NAME, reason { p.rename(w.id, "") })
        (unlock(p, w.id) as UnlockResult.Success).session.use { s -> assertEquals(174, s.exportLwrp("another long password".toCharArray()).size) }
    }

    /** A-57 (device edge case): storage refuses writes (full / read-only). The attempt can't be counted ⇒ no PIN check. */
    @Test fun unwritableAttemptCounterRefusesUnlockAndKeepsTheVault() {
        val p = provider(); val w = createFirst(p, AuthMode.PIN_ONLY)
        val blocker = File(tmp.root, "attempts.bin" + com.lockwallet.custody.local.storage.AtomicFiles.TMP_SUFFIX)
        assertTrue(blocker.mkdir()) // the temp file can't be created: every write fails like ENOSPC
        for (guess in listOf(pin, "111111", "222222", "333333", "444444", "555555", "666666")) {
            assertTrue(guess, runCatching { unlock(p, w.id, guess) }.isFailure)
        }
        assertTrue(blocker.delete())
        assertTrue(unlock(p, w.id) is UnlockResult.Success) // nothing was wiped, and no attempts were burnt for free
    }

    /** R6: words() validates BIP-39 account kind, header metadata, and entropy length cleanly without leaking material. */
    @Test fun r6WordsRejectsKeypairWalletBiometricOnlySessionAndCorruptedHeaderCleanly() {
        val p = provider()
        // 1) Keypair-imported wallet (`isMnemonic == false`, `profile == NONE`) fails with BAD_ACCOUNT and leaks no secret.
        val enc = Fixtures.json("lwrp-v1-encrypted.json")
            .getAsJsonArray("cases")
            .map { it.asJsonObject }
            .first { it["kind"].asInt == 2 }
        val secretHex = enc["material_hex"].asString
        val json = secretHex.hex().joinToString(",", "[", "]") { (it.toInt() and 0xff).toString() }
        val kpWallet = PendingMaterial.fromKeypairJson(json.toCharArray()).use { m ->
            p.seal(p.beginNewVault(AuthMode.PIN_ONLY), m, m.discover()[0], "Chave Importada", newPin = pin.toCharArray())
        }
        (unlock(p, kpWallet.id) as UnlockResult.Success).session.use { s ->
            val ex = runCatching { s.words() }.exceptionOrNull() as CustodyException
            assertEquals(CustodyException.Reason.BAD_ACCOUNT, ex.reason)
            assertFalse(ex.message.orEmpty().contains(secretHex, ignoreCase = true))
        }

        // 2) Valid 12-word and 24-word BIP-39 wallets succeed with PIN, fail with AUTH_REQUIRED without PIN,
        //    and fail with CORRUPTED (never raw IllegalArgumentException) if header kind/length is tampered.
        val v1 = (unlock(p, kpWallet.id) as UnlockResult.Success).session.use { it.pinVerification() }
        val bip12 = PendingMaterial.generate(12).use { m ->
            p.seal(p.beginSealExisting(), m, m.discover(1)[0], "BIP39-12", verification = v1)
        }
        val v2 = (unlock(p, bip12.id) as UnlockResult.Success).session.use { it.pinVerification() }
        val bip24 = PendingMaterial.generate(24).use { m ->
            p.seal(p.beginSealExisting(), m, m.discover(1)[0], "BIP39-24", verification = v2)
        }

        (unlock(p, bip12.id) as UnlockResult.Success).session.use { s ->
            assertEquals(12, s.words().size)
            // Tamper in-memory envelope header kind byte (offset 38 -> KIND_KEYPAIR = 2) -> CORRUPTED.
            val badKindHeader = s.header.copyOf().also { it[38] = 2 }
            s.replaceHeader(badKindHeader)
            assertEquals(CustodyException.Reason.CORRUPTED, reason { s.words() })
            // Short/truncated header -> CORRUPTED.
            s.replaceHeader(ByteArray(10))
            assertEquals(CustodyException.Reason.CORRUPTED, reason { s.words() })
        }

        (unlock(p, bip24.id) as UnlockResult.Success).session.use { s ->
            assertEquals(24, s.words().size)
            // Biometric view-only session (`pinKey == null`) refuses `words()` with AUTH_REQUIRED.
            val bioOnly = UnlockedWallet(s.info, s.materialCopy(), null, ByteArray(16), s.header)
            bioOnly.use { bs ->
                assertEquals(CustodyException.Reason.AUTH_REQUIRED, reason { bs.words() })
            }
        }
    }

    @Test fun lostAttemptMacKeyRecoversAfterMaxLockoutInsteadOfPermanentStorageError() {
        // L-05: the vault-scoped attempt-MAC key is deleted from the Keystore; the KEK survives.
        // Without the fix every PIN unlock throws STORAGE forever; with it the limiter fails closed
        // with the maximum lockout and the correct PIN recovers the vault once it expires.
        val p = provider()
        val w = createFirst(p, AuthMode.PIN_ONLY)
        (unlock(p, w.id) as UnlockResult.Success).session.close()
        val alias = EnvelopeCodec.parse(File(tmp.root, "envelopes/${w.id}.lwle").readBytes()).aliasId()
        kek.deleteAttemptMacKey(alias)
        val locked = unlock(p, w.id)
        assertTrue(locked is UnlockResult.LockedOut)
        assertEquals(24 * HOUR, (locked as UnlockResult.LockedOut).remainingMs)
        // No free guesses were granted by the key recreation: a wrong PIN is still counted.
        assertTrue(unlock(p, w.id) is UnlockResult.LockedOut)
        clock.elapsed += 24 * HOUR
        (unlock(p, w.id) as UnlockResult.Success).session.close()
        assertEquals(0, p.attempts.failures())
    }

    @Test fun concurrentWrongPinUnlocksCountEveryAttempt() {
        // L-15: concurrent completeUnlock calls must serialize on vaultLock; no attempt may be lost.
        val p = provider()
        val w = createFirst(p, AuthMode.PIN_ONLY)
        val pool = Executors.newFixedThreadPool(4)
        val ready = CountDownLatch(4)
        val go = CountDownLatch(1)
        val futs = (1..4).map {
            pool.submit<UnlockResult> {
                ready.countDown(); go.await()
                p.completeUnlock(p.beginUnlock(w.id), "000001".toCharArray())
            }
        }
        ready.await()
        go.countDown()
        val results = futs.map { it.get() }
        pool.shutdown()
        assertTrue(results.all { it is UnlockResult.Failed })
        assertEquals(setOf(1, 2, 3, 4), results.map { (it as UnlockResult.Failed).failures }.toSet())
        assertEquals(4, p.attempts.failures())
    }
}
