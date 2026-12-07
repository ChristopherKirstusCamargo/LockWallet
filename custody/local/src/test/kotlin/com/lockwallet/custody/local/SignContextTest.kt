package com.lockwallet.custody.local

import com.lockwallet.core.crypto.Ed25519Signer
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.MintFacts
import com.lockwallet.core.solana.analyzer.TokenAccountFacts
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.ix.SystemIx
import com.lockwallet.core.solana.ix.TokenIx
import com.lockwallet.core.solana.state.TokenPolicy
import com.lockwallet.core.solana.tx.Blockhash
import com.lockwallet.core.solana.tx.LegacyMessage
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * M-20: custody is the last line of defence, so it must re-run the context-dependent checks
 * with the fresh context the app layer re-read immediately before signing — and refuse a
 * context-dependent operation presented with no context at all. The static revalidation
 * (allowlist, hash, fee cap) is unchanged: a SOL transfer still signs without a context.
 */
class SignContextTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString
    private val bh = Blockhash(ByteArray(32) { 5 })
    private val mint = SolanaPublicKey.of(ByteArray(32) { (it + 11).toByte() })
    private val src = SolanaPublicKey.of(ByteArray(32) { (it + 33).toByte() })
    private val dst = SolanaPublicKey.of(ByteArray(32) { (it + 55).toByte() })

    private fun provider() = LocalSecureProvider(tmp.root, kek, clock)

    private fun pinSession(p: LocalSecureProvider): UnlockedWallet {
        val w = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY)
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }
        val t = p.beginUnlock(w.id)
        return (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session
    }

    private fun tokenMessage(me: SolanaPublicKey) =
        LegacyMessage.compile(me, bh, listOf(
            TokenIx.transferChecked(ProgramIds.SPL_TOKEN_LEGACY, src, mint, dst, me, 1_000_000, 6))).serialize()

    private fun ctx(me: SolanaPublicKey, decimals: Int = 6, frozen: Boolean = false) = AnalysisContext(
        tokenAccounts = mapOf(src to TokenAccountFacts(src, ProgramIds.SPL_TOKEN_LEGACY, mint, me, 5_000_000, false, frozen)),
        mints = mapOf(mint to MintFacts(mint, ProgramIds.SPL_TOKEN_LEGACY, decimals, TokenPolicy.Verdict.OK, false)),
    )

    @Test fun pinSessionSignsTokenTransferWithFreshContext() {
        val p = provider()
        pinSession(p).use { s ->
            val msg = tokenMessage(s.info.address)
            val hash = TransactionAnalyzer.analyze(msg, s.info.address, ctx(s.info.address)).messageHash
            val sig = s.signApproved(msg, hash, ctx(s.info.address))
            assertEquals(64, sig.size)
            assertTrue(Ed25519Signer.verify(s.info.address.toByteArray(), msg, sig))
        }
    }

    @Test fun pinSessionRefusesTokenTransferWithStaleWrongContext() {
        val p = provider()
        pinSession(p).use { s ->
            val me = s.info.address
            val msg = tokenMessage(me)
            // Decimals changed on-chain after prepare: the context the caller passes no longer matches.
            val badDecimals = TransactionAnalyzer.analyze(msg, me, ctx(me, decimals = 0)).messageHash
            assertEquals(CustodyException.Reason.NOT_APPROVED,
                runCatching { s.signApproved(msg, badDecimals, ctx(me, decimals = 0)) }.exceptionOrNull()
                    .let { (it as CustodyException).reason })
            // Source account frozen after prepare: same refusal.
            val frozen = TransactionAnalyzer.analyze(msg, me, ctx(me, frozen = true)).messageHash
            assertEquals(CustodyException.Reason.NOT_APPROVED,
                runCatching { s.signApproved(msg, frozen, ctx(me, frozen = true)) }.exceptionOrNull()
                    .let { (it as CustodyException).reason })
        }
    }

    @Test fun pinSessionRefusesTokenTransferWithoutAnyContext() {
        val p = provider()
        pinSession(p).use { s ->
            val msg = tokenMessage(s.info.address)
            val hash = TransactionAnalyzer.analyze(msg, s.info.address).messageHash
            assertEquals(CustodyException.Reason.NOT_APPROVED,
                runCatching { s.signApproved(msg, hash) }.exceptionOrNull().let { (it as CustodyException).reason })
        }
    }

    @Test fun solTransferWithoutContextStillSigns() {
        val p = provider()
        pinSession(p).use { s ->
            val me = s.info.address
            val msg = LegacyMessage.compile(me, bh, listOf(SystemIx.transfer(me, dst, 10))).serialize()
            val sig = s.signApproved(msg, TransactionAnalyzer.analyze(msg, me).messageHash)
            assertTrue(Ed25519Signer.verify(me.toByteArray(), msg, sig))
        }
    }

    @Test fun lightningAcceptsAnExplicitFreshContext() {
        val p = provider()
        pinSession(p).use { s ->
            val me = s.info.address
            val msg = LegacyMessage.compile(me, bh, listOf(SystemIx.transfer(me, dst, 10))).serialize()
            val sig = s.signLightningApproved(msg, TransactionAnalyzer.analyze(msg, me).messageHash, dst, context = AnalysisContext())
            assertTrue(Ed25519Signer.verify(me.toByteArray(), msg, sig))
        }
    }
}
