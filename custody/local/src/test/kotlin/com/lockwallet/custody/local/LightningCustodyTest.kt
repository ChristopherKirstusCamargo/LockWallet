package com.lockwallet.custody.local

import com.lockwallet.core.crypto.Ed25519Signer
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.ComputeBudgetIx
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Custody-level security invariants for Envio Relâmpago (Carga Rápida):
 *  - Biometric-unlocked sessions can sign ONLY `signLightningApproved` when destination, hash, and
 *    instructions match a single SOL transfer to the exact trusted destination (never `signApproved`).
 *  - Biometric sessions are capped at 0.5 SOL (`500_000_000L`) per transfer inside custody, even
 *    when the caller passes no cap (or a larger one); PIN sessions enforce a caller-supplied cap.
 *  - Any destination substitution, amount tampering, extra instruction, or token transfer is rejected.
 */
class LightningCustodyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val bioKeys = FakeBioKeyStore()
    private val clock = FakeClock()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString
    private val trustedDest = SolanaPublicKey.fromBase58("GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv")
    private val attackerDest = SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")
    private val bh = Blockhash(ByteArray(32) { 5 })

    private fun provider() = LocalSecureProvider(tmp.root, kek, clock, bioKeys = bioKeys)

    private fun setupWallet(): Pair<LocalSecureProvider, String> {
        val p = provider()
        val w = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_AND_BIOMETRIC)
            kek.biometricsPresented = 1
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray(), enableBiometric = true)
        }
        return p to w.id
    }

    private fun bioSession(p: LocalSecureProvider, id: String): UnlockedWallet {
        val bt = p.beginBiometricUnlock(id)
        bioKeys.biometrics = 1
        return p.completeBiometricUnlock(bt)
    }

    private fun pinSession(p: LocalSecureProvider, id: String): UnlockedWallet {
        val t = p.beginUnlock(id)
        kek.biometricsPresented = 1
        return (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session
    }

    @Test fun biometricSessionSignsExactLightningSolTransferAndVerifiesEd25519() {
        val (p, id) = setupWallet()
        bioSession(p, id).use { s ->
            assertFalse(s.viaPin)
            val msg = LegacyMessage.compile(
                s.info.address,
                bh,
                listOf(
                    ComputeBudgetIx.setUnitLimit(1_500),
                    ComputeBudgetIx.setUnitPrice(100_000),
                    SystemIx.transfer(s.info.address, trustedDest, 500_000_000L),
                ),
            ).serialize()
            val hash = TransactionAnalyzer.analyze(msg, s.info.address).messageHash
            val sig = s.signLightningApproved(msg, hash, trustedDest, maxLamports = null)
            assertEquals(64, sig.size)
            assertTrue(Ed25519Signer.verify(s.info.address.toByteArray(), msg, sig))
        }
    }

    @Test fun biometricSessionIsCappedAtHalfSolEvenWithNoCallerCap() {
        val (p, id) = setupWallet()
        bioSession(p, id).use { s ->
            assertFalse(s.viaPin)
            // M-14: 0.5 SOL + 1 lamport with no caller cap must be refused inside custody.
            val overMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_001L))).serialize()
            val overHash = TransactionAnalyzer.analyze(overMsg, s.info.address).messageHash
            try {
                s.signLightningApproved(overMsg, overHash, trustedDest, maxLamports = null)
                fail("biometric session must never sign above the 0.5 SOL cap, even with no caller cap")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
            // A caller-supplied cap larger than 0.5 SOL must not lift the biometric cap either.
            try {
                s.signLightningApproved(overMsg, overHash, trustedDest, maxLamports = 1_000_000_000L)
                fail("caller cap above 0.5 SOL must not lift the biometric cap")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
            // Exactly 0.5 SOL with no caller cap still signs.
            val okMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_000L))).serialize()
            val okHash = TransactionAnalyzer.analyze(okMsg, s.info.address).messageHash
            val sig = s.signLightningApproved(okMsg, okHash, trustedDest, maxLamports = null)
            assertEquals(64, sig.size)
            assertTrue(Ed25519Signer.verify(s.info.address.toByteArray(), okMsg, sig))
        }
    }

    @Test fun biometricSessionStillRefusesTraditionalSignApproved() {
        val (p, id) = setupWallet()
        bioSession(p, id).use { s ->
            val msg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 100_000L))).serialize()
            val hash = TransactionAnalyzer.analyze(msg, s.info.address).messageHash
            try {
                s.signApproved(msg, hash)
                fail("biometric session must never invoke traditional signApproved")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.AUTH_REQUIRED, e.reason)
            }
        }
    }

    @Test fun destinationSubstitutionAndHashMismatchAreRejected() {
        val (p, id) = setupWallet()
        bioSession(p, id).use { s ->
            val attackerMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, attackerDest, 100_000L))).serialize()
            val attackerHash = TransactionAnalyzer.analyze(attackerMsg, s.info.address).messageHash
            // Even if attackerHash matches attackerMsg, expectedDestination = trustedDest rejects it!
            try {
                s.signLightningApproved(attackerMsg, attackerHash, trustedDest)
                fail("must reject destination mismatch")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }

            // Swapping message bytes relative to approvedHash is also rejected.
            val trustedMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 100_000L))).serialize()
            val trustedHash = TransactionAnalyzer.analyze(trustedMsg, s.info.address).messageHash
            try {
                s.signLightningApproved(attackerMsg, trustedHash, attackerDest)
                fail("must reject hash mismatch")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
        }
    }

    @Test fun pinOnlyHardCapOfHalfSolIsEnforcedInsideCustody() {
        val (p, id) = setupWallet()
        pinSession(p, id).use { s ->
            val okMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_000L))).serialize()
            val okHash = TransactionAnalyzer.analyze(okMsg, s.info.address).messageHash
            val sig = s.signLightningApproved(okMsg, okHash, trustedDest, maxLamports = 500_000_000L)
            assertTrue(Ed25519Signer.verify(s.info.address.toByteArray(), okMsg, sig))

            val overMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_001L))).serialize()
            val overHash = TransactionAnalyzer.analyze(overMsg, s.info.address).messageHash
            try {
                s.signLightningApproved(overMsg, overHash, trustedDest, maxLamports = 500_000_000L)
                fail("0.5 SOL + 1 lamport must be refused by custody cap")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
        }
    }

    /**
     * T4 (L-26): the 0.5 SOL PIN-only cap lives in the session, not in the caller's boolean —
     * a PIN session must refuse an over-cap transfer even when the caller passes no cap at all
     * (or a wrong, larger one). A biometric session is capped the same way (M-14): 1.25 SOL
     * is refused, exactly 0.5 SOL still signs.
     */
    @Test fun pinOnlyCapIsEnforcedEvenWhenCallerPassesNoCap() {
        val (p, id) = setupWallet()
        pinSession(p, id).use { s ->
            assertTrue(s.viaPin)
            val overMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_001L))).serialize()
            val overHash = TransactionAnalyzer.analyze(overMsg, s.info.address).messageHash
            for (cap in listOf<Long?>(null, 10_000_000_000L)) {
                try {
                    s.signLightningApproved(overMsg, overHash, trustedDest, maxLamports = cap)
                    fail("PIN session must refuse > 0.5 SOL with cap=$cap")
                } catch (e: CustodyException) {
                    assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
                }
            }
            // Exactly at the cap, with no caller cap, a PIN session still signs.
            val atCapMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_000L))).serialize()
            val atCapHash = TransactionAnalyzer.analyze(atCapMsg, s.info.address).messageHash
            val sig = s.signLightningApproved(atCapMsg, atCapHash, trustedDest, maxLamports = null)
            assertTrue(Ed25519Signer.verify(s.info.address.toByteArray(), atCapMsg, sig))
        }
        bioSession(p, id).use { s ->
            assertFalse(s.viaPin)
            // M-14: a biometric session is capped at 0.5 SOL too — 1.25 SOL must be refused.
            val bigMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 1_250_000_000L))).serialize()
            val bigHash = TransactionAnalyzer.analyze(bigMsg, s.info.address).messageHash
            try {
                s.signLightningApproved(bigMsg, bigHash, trustedDest, maxLamports = null)
                fail("biometric session must refuse > 0.5 SOL")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
            val bioAtCapMsg = LegacyMessage.compile(s.info.address, bh, listOf(SystemIx.transfer(s.info.address, trustedDest, 500_000_000L))).serialize()
            val bioAtCapHash = TransactionAnalyzer.analyze(bioAtCapMsg, s.info.address).messageHash
            assertEquals(64, s.signLightningApproved(bioAtCapMsg, bioAtCapHash, trustedDest, maxLamports = null).size)
        }
    }

    @Test fun extraInstructionsAndTokenTransfersAreRejectedInLightningSigning() {
        val (p, id) = setupWallet()
        bioSession(p, id).use { s ->
            val twoTransfers = LegacyMessage.compile(
                s.info.address,
                bh,
                listOf(
                    SystemIx.transfer(s.info.address, trustedDest, 100_000L),
                    SystemIx.transfer(s.info.address, attackerDest, 100_000L),
                ),
            ).serialize()
            val twoHash = TransactionAnalyzer.analyze(twoTransfers, s.info.address).messageHash
            try {
                s.signLightningApproved(twoTransfers, twoHash, trustedDest)
                fail("multiple transfers must be rejected")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }

            val tokenMsg = LegacyMessage.compile(
                s.info.address,
                bh,
                listOf(
                    TokenIx.transferChecked(
                        ProgramIds.SPL_TOKEN_LEGACY,
                        attackerDest,
                        ProgramIds.NATIVE_MINT,
                        trustedDest,
                        s.info.address,
                        100L,
                        9,
                    ),
                ),
            ).serialize()
            val tokenHash = TransactionAnalyzer.analyze(tokenMsg, s.info.address).messageHash
            try {
                s.signLightningApproved(tokenMsg, tokenHash, trustedDest)
                fail("non-SOL transfer must be rejected")
            } catch (e: CustodyException) {
                assertEquals(CustodyException.Reason.NOT_APPROVED, e.reason)
            }
        }
    }

    @Test fun lightningPolicyMacKeyIsDistinctFromTxJournalMacKey() {
        val (p, _) = setupWallet()
        val payload = "same-payload".toByteArray()
        val jMac = p.transactionJournalMac(payload)
        val lMac = p.lightningPolicyMac(payload)
        assertEquals(32, jMac.size)
        assertEquals(32, lMac.size)
        assertFalse(jMac.contentEquals(lMac))
    }
}
