package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.policy.Lookalike
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.tx.TransactionState
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.BioKeyStore
import com.lockwallet.custody.local.keystore.BioOperation
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.data.rpc.Cluster
import com.lockwallet.data.rpc.LightningMultiplier
import com.lockwallet.data.rpc.MAINNET_PRIMARY
import com.lockwallet.data.rpc.MAINNET_SECONDARY
import com.lockwallet.data.rpc.RpcException
import com.lockwallet.data.rpc.RpcTransport
import com.lockwallet.data.rpc.TxJournal
import com.lockwallet.data.rpc.TxKind
import com.lockwallet.data.rpc.TxRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.KeyPairGenerator
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private class TestBioKeyStore : BioKeyStore {
    private val keys = mutableMapOf<String, java.security.KeyPair>()
    private val macKeys = mutableMapOf<String, ByteArray>()

    override fun create(aliasId: ByteArray): KeySecurityLevel {
        val a = BioKeyStore.alias(aliasId)
        keys[a] = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        macKeys[BioKeyStore.macAlias(aliasId)] = ByteArray(32).also(SecureRandom()::nextBytes)
        return KeySecurityLevel.TRUSTED_ENVIRONMENT
    }

    override fun exists(aliasId: ByteArray): Boolean = BioKeyStore.alias(aliasId) in keys

    override fun publicKey(aliasId: ByteArray): ByteArray =
        keys[BioKeyStore.alias(aliasId)]?.public?.encoded ?: throw KekException(KekException.Kind.NOT_FOUND)

    override fun mac(aliasId: ByteArray, data: ByteArray): ByteArray {
        val k = macKeys[BioKeyStore.macAlias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(data)
    }

    override fun delete(aliasId: ByteArray) {
        keys.remove(BioKeyStore.alias(aliasId))
        macKeys.remove(BioKeyStore.macAlias(aliasId))
    }

    override fun decryptor(aliasId: ByteArray): BioOperation {
        val kp = keys[BioKeyStore.alias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        val c = Cipher.getInstance(BioKeyStore.TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, kp.private, BioKeyStore.OAEP)
        return object : BioOperation {
            override val cipher: Cipher = c
            override fun finish(input: ByteArray): ByteArray = c.doFinal(input)
        }
    }
}

/**
 * Routes Mainnet traffic to two independent scripted fakes so a lying primary can be told apart from
 * a truthful secondary (H-07). The production code must never learn which URL it talks to from here;
 * the split exists only to script the two endpoints independently.
 */
private class DualRpc(val primary: AppFakeRpc, val secondary: AppFakeRpc) : RpcTransport {
    override fun post(url: String, body: String, maxBytes: Int): String = when (url) {
        MAINNET_PRIMARY -> primary.post(url, body, maxBytes)
        MAINNET_SECONDARY -> secondary.post(url, body, maxBytes)
        else -> throw RpcException(RpcException.Kind.TRANSPORT, "unknown test endpoint $url")
    }

    val sent: List<String> get() = primary.sent + secondary.sent
}

/**
 * TST3 — regression tests for the LockWallet v5.13.0 remediation (lot "limites/SOL/SPL/destinatários/RPC").
 *
 *  - H-06: a confidential withdrawal (`withdraw_sol`) to any "own" wallet is exempt from the daily limit
 *    and from the new-destination defences. The limit half runs through `enforcePrivacyPolicy`, whose
 *    only callers need the native Privacy Rings session (not available under Robolectric); it is covered
 *    here through its observable sibling in the same exemption — `withdrawProtections`/`isNewDestination`
 *    treating an imported own wallet as "known" — and the limit half is documented in REPORT.md.
 *  - H-07: `sendLightningSol` validates balance, executable destination and rent with a single RPC.
 *  - H-08: `sendLightningSol` / `validateNewLightningAddress` never call the new-destination defences.
 *  - M-15: SPL/Token-2022 sends ignore the daily limit entirely.
 *  - M-16: a spend is recorded only after the broadcast; death (or a journal failure) in between loses
 *    the debit, and nothing recomposes it from the journal on restart.
 *  - M-20: custody revalidates without on-chain context — checks from `prepare` expire before signing.
 *
 * TDD contract: every test FAILS on the v5.12.0 code and must PASS once the remediation lands. No
 * production code is touched here; only the tests.
 */
@RunWith(RobolectricTestRunner::class)
class Tst3RemediationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val bob = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val trusted1 = bob
    private val t0 = 1_800_000_000_000L
    private val mintA = SolanaPublicKey.fromBase58("4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU")

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(20)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertFalse("operation timed out", c.busy)
    }

    private fun setDeviceBiometrics(available: Boolean) {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        val shadowBm = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm)
        shadowBm.setCanAuthenticate(available)
    }

    private fun newController(
        rpc: RpcTransport,
        dataDir: File = tmp.newFolder("app-data"),
        custodyDir: File = tmp.newFolder("custody-data"),
        clock: Clock = Clock(),
        bioAllowed: () -> Boolean = { true },
        bioPrompts: MutableList<String> = mutableListOf(),
        bioKeys: BioKeyStore? = TestBioKeyStore(),
        kek: SoftKek = SoftKek(),
    ): AppController {
        val p = LocalSecureProvider(custodyDir, kek, clock, bioKeys = bioKeys)
        val c = AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx),
            null,
            { _, title ->
                bioPrompts += title
                bioAllowed()
            },
            transport = rpc,
            dataDir = dataDir,
        )
        c.start()
        return c
    }

    private fun onboard(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(
            RestoreKind.PHRASE,
            "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray(),
        )
        await(c)
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Principal")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        await(c)
        c.home()
    }

    /** Seals a second, unrelated wallet into the same vault (the H-06 "attacker wallet" import). */
    private fun addWalletByCreate(c: AppController, name: String): String {
        c.startFlow(FlowMode.CREATE)
        c.draft!!.words = 24
        c.generatePhrase(); await(c)
        c.beginQuiz(); await(c)
        c.quizPassed()
        c.submitName(name)
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(pin.toCharArray(), AuthPurpose.SealDraft); await(c)
        assertNull(c.error)
        return (c.screen as Screen.Detail).walletId
    }

    /** A valid address that imitates [known]: same leading base58 characters, different key. */
    private fun lookalikeOf(known: String): String {
        val bytes = SolanaPublicKey.fromBase58(known).toByteArray().copyOf()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x5A).toByte()
        return Base58.encode(bytes)
    }

    private fun seedTokenHolding(rpc: AppFakeRpc, me: SolanaPublicKey) {
        val p = ProgramIds
        rpc.accounts[mintA.toBase58()] = Triple(p.SPL_TOKEN_LEGACY.toBase58(), 1_461_600, TokenImages.mint(6))
        val myAta = Pda.associatedTokenAddress(me, mintA, p.SPL_TOKEN_LEGACY)
        rpc.accounts[myAta.toBase58()] = Triple(
            p.SPL_TOKEN_LEGACY.toBase58(), 2_039_280,
            TokenImages.account(mintA.toByteArray(), me.toByteArray(), 5_000_000),
        )
    }

    // ---------------------------------------------------------------- H-06

    /**
     * H-06 (destination-defence half): `isNewDestination` returns "known" for every address in
     * `ownAddresses`, so a withdrawal to an imported attacker wallet demands neither the
     * new-recipient acknowledgement nor the typed address tail. The withdrawal must treat any own
     * wallet other than the one being withdrawn from as a new destination.
     */
    @Test fun withdrawToAnImportedOwnWalletMustDemandNewDestinationConfirmation() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        val victim = c.chain.wallet()!!
        val attackerId = addWalletByCreate(c, "Atacante")
        val attacker = c.wallets.single { it.id == attackerId }
        assertTrue(attacker.address != victim.address)
        c.chain.select(victim.id)
        val (_, ack, suffix) = c.chain.withdrawProtections(attacker.address, victim, t0)
        assertNotNull("a withdrawal to an imported own wallet must demand the new-destination acknowledgement", ack)
        assertNotNull("a withdrawal to an imported own wallet must demand the typed address tail", suffix)
    }

    /** Control: withdrawing back to the wallet that owns the confidential balance stays frictionless. */
    @Test fun withdrawToTheActiveWalletStaysFrictionless() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        val victim = c.chain.wallet()!!
        val (_, ack, suffix) = c.chain.withdrawProtections(victim.address, victim, t0)
        assertNull(ack)
        assertNull(suffix)
    }

    // ---------------------------------------------------------------- H-07

    /**
     * H-07 (inflated balance): the primary claims 100 SOL while the independent secondary reports the
     * truthful 0.1 SOL. `sendLightningSol` reads `reader.balance` (single-source) today, so the
     * 0.75 SOL send is authorised against money that is not there. After the fix the lightning path
     * must use the cross-checked read, like the traditional send does.
     */
    @Test fun lightningSendMustNotTrustAnInflatedPrimaryBalance() {
        setDeviceBiometrics(true)
        val primary = AppFakeRpc()
        val secondary = AppFakeRpc()
        val rpc = DualRpc(primary, secondary)
        val c = newController(rpc)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        primary.handlers["getBalance"] = { """{"context":{"slot":1},"value":100000000000}""" }
        secondary.handlers["getBalance"] = { """{"context":{"slot":1},"value":100000000}""" }
        c.chain.sendLightningSol(trusted1, "0,75", LightningMultiplier.X3); await(c)
        assertNotNull("a 0.75 SOL lightning send must be refused when the truthful balance is 0.1 SOL", c.error)
        assertEquals("nothing must be broadcast when the cross-checked balance check fails", 0, rpc.sent.distinct().size)
        assertNull(c.chain.lightningPrepared)
    }

    /**
     * H-07 (executable destination): the primary answers "no account" for an address that is in fact a
     * program account; the secondary reports `executable=true`. The `DEST_EXECUTABLE` gate — the only
     * defence against losing the whole amount into a program account — is single-source today, so the
     * send is authorised. After the fix the lightning path must use the cross-checked account read.
     */
    @Test fun lightningSendMustNotTrustAPrimaryThatHidesAnExecutableDestination() {
        setDeviceBiometrics(true)
        val primary = AppFakeRpc()
        val secondary = AppFakeRpc()
        val rpc = DualRpc(primary, secondary)
        val c = newController(rpc)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        secondary.handlers["getAccountInfo"] = { b ->
            if (b.contains(trusted1)) """{"context":{"slot":1},"value":{"lamports":1000000,"owner":"11111111111111111111111111111111","data":["","base64"],"executable":true,"rentEpoch":0}}"""
            else """{"context":{"slot":1},"value":null}"""
        }
        c.chain.sendLightningSol(trusted1, "0,75", LightningMultiplier.X3); await(c)
        assertNotNull("a lightning send to an executable account must be refused once the secondary reports executable=true", c.error)
        assertEquals("nothing must be broadcast to an executable destination", 0, rpc.sent.distinct().size)
    }

    // ---------------------------------------------------------------- H-08

    /**
     * H-08 (registration): `validateNewLightningAddress` never consults `Lookalike`, so an address that
     * imitates a known contact can be registered as "trusted" without any friction. Registration of a
     * lookalike must be refused (or at least surfaced) — the traditional flow warns about it.
     */
    @Test fun registeringALookalikeLightningAddressMustBeRefused() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        c.chain.policy.addContact(bob, "Corretora", t0)
        val lookalike = lookalikeOf(bob)
        assertTrue("test fixture must actually be a lookalike", Lookalike.similar(lookalike, bob))
        val err = runCatching { runBlocking { c.chain.validateNewLightningAddress(lookalike, "Reserva") } }.exceptionOrNull()
        assertTrue("registering an address that imitates a known contact must be refused (got $err)", err is ChainModel.UserError)
    }

    /**
     * H-08 (send): once a lookalike is registered as trusted, later lightning sends are frictionless —
     * no lookalike warning, no typed tail, no acknowledgement. The send must not complete silently:
     * it must either be blocked (or gated on an acknowledgement the test never gives) or carry the
     * same lookalike warning the traditional flow shows (`S.similarTo`).
     */
    @Test fun lightningSendToALookalikeMustNotProceedSilently() {
        setDeviceBiometrics(true)
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        c.chain.policy.addContact(bob, "Corretora", t0)
        val lookalike = lookalikeOf(bob)
        assertTrue("test fixture must actually be a lookalike", Lookalike.similar(lookalike, bob))
        // The attacker plants the lookalike once (PIN + biometric + 1 h cooldown); later sends must not be frictionless.
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(lookalike, "Reserva")); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        val sentBefore = rpc.sent.distinct().size
        c.chain.sendLightningSol(lookalike, "0,1", LightningMultiplier.X2); await(c)
        val prompt = c.lastLightningPromptContext?.second.orEmpty()
        val warned = prompt.contains(bob) &&
            (prompt.contains("parece") || prompt.contains("envenenamento") || prompt.contains("ATENÇÃO"))
        val blocked = rpc.sent.distinct().size == sentBefore && c.error != null
        assertTrue(
            "a lightning send to a lookalike of a known contact must warn or block (error=${c.error}, prompt=${c.lastLightningPromptContext})",
            warned || blocked,
        )
    }

    // ---------------------------------------------------------------- M-15

    /**
     * M-15: `enforcePolicy` forces `lamports = 0` for `SEND_TOKEN` and `submitSigned` only records
     * `SEND_SOL`, so token sends ignore the daily limit entirely. With a 1-lamport limit already
     * exhausted, sending 1.5 tokens of real value must be refused — whatever the fix counts (token
     * SOL value, or at minimum fee + rent), it is positive, and an unknown price must fail closed.
     */
    @Test fun tokenSendMustObeyTheDailyLimit() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        val me = c.chain.wallet()!!.address
        seedTokenHolding(rpc, me)
        c.chain.policy.requestLimit(1L, t0)
        c.chain.policy.recordSpend(1L, t0)
        assertEquals(0L, c.chain.policy.remaining(t0))
        val myAta = Pda.associatedTokenAddress(me, mintA, ProgramIds.SPL_TOKEN_LEGACY)
        c.chain.reviewToken(myAta.toBase58(), bob, "1,5"); await(c)
        assertNotNull("a token send must be refused once the daily limit is exhausted (error=${c.error})", c.error)
        assertNull("no token transfer may be prepared once the daily limit is exhausted", c.chain.prepared)
        assertEquals(0, rpc.sent.distinct().size)
    }

    // ---------------------------------------------------------------- M-16

    /**
     * M-16: the spend is recorded only after the broadcast (`submitSigned` -> `recordPolicySpend`),
     * and nothing ever recomposes the ledger from the journal. This test builds the exact gap state —
     * the journal holds a 0.5 SOL send, the policy ledger holds nothing (as after a process death
     * between broadcast and `recordPolicySpend`) — restarts the app on the same directories and
     * requires the daily limit to see the journalled spend again.
     */
    @Test fun spendLostBetweenBroadcastAndPolicyRecordMustBeRecomposedFromTheJournalOnRestart() {
        val rpc = AppFakeRpc()
        val dataDir = tmp.newFolder("d-m16")
        val custodyDir = tmp.newFolder("c-m16")
        val kek = SoftKek()
        val bioKeys = TestBioKeyStore()
        val c1 = newController(rpc, dataDir, custodyDir, kek = kek, bioKeys = bioKeys)
        onboard(c1)
        val me = c1.chain.wallet()!!.address.toBase58()
        c1.chain.policy.requestLimit(1_000_000_000L, t0)
        val sig = Base58.encode(ByteArray(64) { 7 })
        TxJournal(File(dataDir, "tx-journal.json")).put(
            TxRecord(
                sig, Cluster.MAINNET, me, TxKind.SEND_SOL, "0,5 SOL", bob, 500_000_000L, 9, null, null,
                250L, 5000L, TransactionState.SUBMITTED, t0 - 1_000_000L, t0 - 1_000_000L, t0 - 1_000_000L, 1, null,
            ),
        )
        // Restart the app on the same directories (same vault, same policy store, same journal).
        val c2 = newController(rpc, dataDir, custodyDir, kek = kek, bioKeys = bioKeys)
        c2.submitPin(pin.toCharArray(), null); await(c2)
        assertTrue(c2.unlocked)
        runBlocking { c2.chain.reconcileTick() }
        assertEquals(
            "the 0.5 SOL send in the journal must count toward the daily limit after restart",
            500_000_000L, c2.chain.policy.remaining(t0),
        )
        // User-visible consequence: a further 0.6 SOL send exceeds the remaining 0.5 SOL.
        c2.chain.reviewSol(bob, "0,6", max = false); await(c2)
        assertNotNull("a 0.6 SOL send must be refused once the journal spend is recomposed", c2.error)
        assertEquals(0, rpc.sent.distinct().size)
    }

    // ---------------------------------------------------------------- M-20

    /**
     * M-20 (TOCTOU): `prepare` analyses the token transfer with an `AnalysisContext` (destination token
     * account unfrozen), but `signApproved` re-runs the analyser without any context, so the blocking
     * `TOKEN_UNVERIFIED_CONTEXT` finding is silently dropped at the last line of defence. Here the
     * freeze authority freezes the destination token account after `prepare` and before the PIN;
     * signing must refuse (or the sign path must re-read the context) instead of broadcasting.
     */
    @Test fun signingMustRevalidateTokenAccountStateChangedAfterPrepare() {
        val rpc = AppFakeRpc()
        val c = newController(rpc)
        onboard(c)
        val me = c.chain.wallet()!!.address
        val p = ProgramIds
        val bobKey = SolanaPublicKey.fromBase58(bob)
        seedTokenHolding(rpc, me)
        // Destination is an existing token account of the same mint, unfrozen at review time.
        val destTok = Pda.associatedTokenAddress(bobKey, mintA, p.SPL_TOKEN_LEGACY)
        rpc.accounts[destTok.toBase58()] = Triple(
            p.SPL_TOKEN_LEGACY.toBase58(), 2_039_280,
            TokenImages.account(mintA.toByteArray(), bobKey.toByteArray(), 0),
        )
        val myAta = Pda.associatedTokenAddress(me, mintA, p.SPL_TOKEN_LEGACY)
        c.chain.reviewToken(myAta.toBase58(), destTok.toBase58(), "1,5"); await(c)
        assertEquals(c.error, Screen.Review, c.screen)
        assertTrue(c.chain.prepared!!.signable)
        // Between prepare and sign, the freeze authority freezes the destination token account.
        val frozen = TokenImages.account(mintA.toByteArray(), bobKey.toByteArray(), 0).copyOf().also { it[108] = 2 }
        rpc.accounts[destTok.toBase58()] = Triple(p.SPL_TOKEN_LEGACY.toBase58(), 2_039_280, frozen)
        c.chain.authorize(); await(c)
        assertTrue(c.screen is Screen.Authorize)
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); await(c)
        assertEquals("a token transfer to an account frozen after prepare must not be signed or broadcast", 0, rpc.sent.distinct().size)
        assertNotNull("the frozen-destination refusal must surface to the user", c.error)
    }
}
