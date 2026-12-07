package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.app.ui.S
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TransactionAnalyzer
import com.lockwallet.core.solana.tx.WireTransaction
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.BioKeyStore
import com.lockwallet.custody.local.keystore.BioOperation
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.rpc.LightningMultiplier
import com.lockwallet.data.rpc.RpcException
import com.lockwallet.data.rpc.RpcTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private class TestBioKeyStore : BioKeyStore {
    private val keys = mutableMapOf<String, KeyPair>()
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
 * Full security, cooldown, authentication, and fee-isolation tests for Envio Relâmpago (Carga Rápida).
 */
@RunWith(RobolectricTestRunner::class)
class LightningPolicyAndFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val trusted2 = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"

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
        dataDir: File = tmp.newFolder("app-data"),
        custodyDir: File = tmp.newFolder("custody-data"),
        clock: Clock = Clock(),
        rpc: AppFakeRpc = AppFakeRpc(),
        transport: RpcTransport? = null,
        bioAllowed: () -> Boolean = { true },
        bioPrompts: MutableList<String> = mutableListOf(),
        bioKeys: BioKeyStore? = TestBioKeyStore(),
        kek: SoftKek = SoftKek(),
    ): Triple<AppController, AppFakeRpc, LocalSecureProvider> {
        val p = LocalSecureProvider(custodyDir, kek, clock, bioKeys = bioKeys)
        val c = AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL },
            PriceService(emptyList(), { 0L }),
            { _, title ->
                bioPrompts += title
                bioAllowed()
            },
            transport = transport ?: rpc,
            dataDir = dataDir,
        )
        c.start()
        return Triple(c, rpc, p)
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

    @Test fun purePolicyEnforces1HourDualClockCooldownAndResistsClockRollback() {
        val file = tmp.newFile("lp.json").also { it.delete() }
        val key = ByteArray(32) { (it + 3).toByte() }
        val mac: (ByteArray) -> ByteArray = { d ->
            javax.crypto.Mac.getInstance("HmacSHA256").apply {
                init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
            }.doFinal(d)
        }
        val pol = LightningPolicy(file, mac)
        val net0 = 1_800_000_000_000L
        val boot0 = 5
        val el0 = 100_000L

        // First address at 14:00 succeeds.
        pol.addTrustedAddress(trusted1, "Carteira pessoal", net0, boot0, el0)
        assertEquals(1, pol.trustedAddresses().size)

        // 14:20 (+20 min) -> blocked, 40 min remaining.
        assertTrue(pol.remainingCooldownMs(net0 + 20 * 60_000L, boot0, el0 + 20 * 60_000L) > 0L)
        try {
            pol.addTrustedAddress(trusted2, "Reserva", net0 + 20 * 60_000L, boot0, el0 + 20 * 60_000L)
            fail("must block second address within 1 hour")
        } catch (_: IllegalArgumentException) {}

        // 14:59 (+59 min) -> still blocked.
        assertTrue(pol.remainingCooldownMs(net0 + 59 * 60_000L, boot0, el0 + 59 * 60_000L) > 0L)

        // Restart app (reload from disk) -> still blocked!
        val reloaded = LightningPolicy(file, mac)
        assertTrue(reloaded.remainingCooldownMs(net0 + 59 * 60_000L, boot0, el0 + 59 * 60_000L) > 0L)

        // Manipulate network/device clock backwards or only advance one clock -> still blocked!
        assertEquals(
            LightningPolicy.COOLDOWN_MS,
            reloaded.remainingCooldownMs(net0 - 10_000L, boot0, el0 + 10_000L),
        )
        // Advancing network clock to +2h while monotonic elapsed on the same boot is only +10s -> STILL blocked!
        assertTrue(reloaded.remainingCooldownMs(net0 + 2 * 3_600_000L, boot0, el0 + 10_000L) > 3_500_000L)

        // Rebooted while offline (networkMs == null, boot != boot0) -> fails closed!
        assertEquals(LightningPolicy.COOLDOWN_MS, reloaded.remainingCooldownMs(null, boot0 + 1, 5_000L))

        // Invalid Solana address rejected.
        try {
            reloaded.addTrustedAddress("not-a-solana-address", "Inválido", net0 + 3_600_000L, boot0, el0 + 3_600_000L)
            fail("invalid Solana address must fail")
        } catch (_: IllegalArgumentException) {}

        // 15:00 (+60 min on both clocks) -> unlocked!
        assertEquals(0L, reloaded.remainingCooldownMs(net0 + 3_600_000L, boot0, el0 + 3_600_000L))
        reloaded.addTrustedAddress(trusted2, "Carteira reserva", net0 + 3_600_000L, boot0, el0 + 3_600_000L)
        assertEquals(2, reloaded.trustedAddresses().size)

        // Tampering the file fails closed.
        val raw = file.readBytes()
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 0xFF).toByte()
        file.writeBytes(raw)
        assertTrue(reloaded.isTampered())
        assertTrue(reloaded.trustedAddresses().isEmpty())
    }

    @Test fun clearWipesPolicyAndTempFile() {
        // M-09: clearing the policy (last wallet deleted) removes the file and any stale temp.
        val file = tmp.newFile("lp-clear.json").also { it.delete() }
        val pol = LightningPolicy(file, null)
        pol.addTrustedAddress(trusted1, "Carteira pessoal", 1_800_000_000_000L, 5, 100_000L)
        assertEquals(1, pol.trustedAddresses().size)
        File(file.parentFile, file.name + ".tmp").writeBytes(byteArrayOf(1, 2, 3))
        pol.clear()
        assertFalse(file.exists())
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())
        assertEquals(emptyList<com.lockwallet.app.policy.LightningPolicy.TrustedAddress>(), LightningPolicy(file, null).trustedAddresses())
    }

    @Test fun staleTempFileIsDroppedByTheNextSave() {
        // M-10: a temp file left by an interrupted save is dropped by the next save, not kept.
        val file = tmp.newFile("lp-tmp.json").also { it.delete() }
        val pol = LightningPolicy(file, null)
        File(file.parentFile, file.name + ".tmp").writeBytes(byteArrayOf(9, 9, 9))
        pol.setMultiplier(com.lockwallet.data.rpc.LightningMultiplier.X3)
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())
        assertEquals(com.lockwallet.data.rpc.LightningMultiplier.X3, pol.multiplier())
    }

    @Test fun settingsAndAddressRegistrationRequirePinAndBiometric() {
        setDeviceBiometrics(true)
        var bioOk = false
        val prompts = mutableListOf<String>()
        val (c, rpc, _) = newController(bioAllowed = { bioOk }, bioPrompts = prompts)
        // Onboard with bioOk = true temporarily
        bioOk = true
        onboard(c)

        // Opening Lightning settings requires PIN + biometric.
        c.openLightningSettings()
        assertEquals(Screen.Authorize(AuthPurpose.OpenLightningSettings), c.screen)
        assertFalse(c.lightningSettingsAuthorized)

        // Refusing biometric prevents opening settings even with PIN.
        bioOk = false
        c.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings); await(c)
        assertFalse(c.lightningSettingsAuthorized)
        assertFalse(c.screen == Screen.Settings(SettingsSection.LIGHTNING))

        // Granting biometric + PIN unlocks Lightning settings.
        bioOk = true
        c.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings); await(c)
        assertTrue(c.lightningSettingsAuthorized)
        assertEquals(Screen.Settings(SettingsSection.LIGHTNING), c.screen)

        // Registering address without auth does not add silently; goes through Authorize.
        c.requestAddLightningAddress(trusted1, "Carteira pessoal"); await(c)
        assertTrue(c.screen is Screen.Authorize)
        assertTrue(c.chain.lightningPolicy.trustedAddresses().isEmpty())

        // Complete PIN + biometric to register.
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Carteira pessoal")); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)
        assertEquals("Carteira pessoal", c.chain.lightningPolicy.trustedAddresses().single().label)

        // Second address within 1 hour is blocked.
        c.requestAddLightningAddress(trusted2, "Segunda"); await(c)
        assertNotNull(c.error)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)

        // Advance network clock only (monotonic stayed at 10s) -> still blocked!
        rpc.blockTimeSec += 7200L
        c.requestAddLightningAddress(trusted2, "Segunda"); await(c)
        assertNotNull(c.error)
    }

    @Test fun biometricSendDoesNotAskPinAgainAndRejectsCancelledBiometric() {
        setDeviceBiometrics(true)
        var bioOk = true
        val prompts = mutableListOf<String>()
        val clock = Clock()
        val dataDir = tmp.newFolder("d1")
        val custodyDir = tmp.newFolder("c1")
        val (c, rpc, _) = newController(dataDir, custodyDir, clock, bioAllowed = { bioOk }, bioPrompts = prompts)
        onboard(c)
        val me = c.chain.wallet()!!.address

        // Register trusted address.
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertTrue(c.lightningBiometricReady)

        // Attempt send with cancelled biometric -> must NOT send!
        // M-24: preparing lands on the Lightning Review screen first; no biometric prompt yet.
        bioOk = false
        prompts.clear()
        // M-14 (merge): 0,5 SOL, not 0,75 — the biometric cap rejects 0,75 before any RPC.
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X3, typedTail = "DBBv"); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        assertNotNull(c.chain.lightningPrepared)
        assertNotNull(c.chain.lightningReview)
        assertTrue(prompts.isEmpty())
        assertEquals(0, rpc.sent.size)
        c.chain.authorizeLightning(); await(c)
        assertTrue(prompts.isNotEmpty())
        assertEquals(0, rpc.sent.size)
        assertEquals(S.BIO_CANCELLED, c.error)

        // Confirm with biometric -> signs and broadcasts without requiring PIN screen!
        bioOk = true
        // M-14 (merge): 0,5 SOL, not 0,75 — the biometric cap rejects 0,75 before any RPC.
        // H-08: the typed tail is still required (new destination, first confirmed send).
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X3, typedTail = "DBBv"); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        assertEquals(0, rpc.sent.size)
        c.chain.authorizeLightning(); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
        val msgBytes = WireTransaction.split(Base64.getDecoder().decode(rpc.sent.first())).second
        val analysis = TransactionAnalyzer.analyze(msgBytes, me)
        val transfer = analysis.ops.filterIsInstance<Op.SolTransfer>().single()
        assertEquals(trusted1, transfer.to.toBase58())
        assertEquals(500_000_000L, transfer.lamports)
        assertEquals(150_000L, analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports)
    }

    @Test fun pinOnlyModeEnforcesPinAndHalfSolLimit() {
        setDeviceBiometrics(false)
        val (c, rpc, _) = newController(bioKeys = null)
        onboard(c)
        assertFalse(c.lightningBiometricReady)

        // Register trusted address (with PIN).
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)

        // Above 0.5 SOL must be blocked in PIN-only mode.
        c.chain.sendLightningSol(trusted1, "0,51", LightningMultiplier.X2); await(c)
        assertNotNull(c.error)
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)

        // At 0.5 SOL, prepares and shows the Lightning Review screen; confirming it
        // requires the PIN screen (AuthPurpose.LightningSign). M-24: nothing is sent
        // before the review is confirmed.
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        assertNotNull(c.chain.lightningPrepared)
        assertNotNull(c.chain.lightningReview)
        assertEquals(0, rpc.sent.size)
        c.chain.authorizeLightning(); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        assertEquals(0, rpc.sent.size)

        // Enter PIN -> broadcasts.
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun biometricSendAboveHalfSolIsRejectedBeforeBiometricPrompt() {
        setDeviceBiometrics(true)
        var bioOk = true
        val prompts = mutableListOf<String>()
        val (c, rpc, _) = newController(bioAllowed = { bioOk }, bioPrompts = prompts)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertTrue(c.lightningBiometricReady)

        // M-14: above 0.5 SOL must be blocked in biometric mode too — before any prompt.
        c.chain.sendLightningSol(trusted1, "0,51", LightningMultiplier.X2); await(c)
        assertNotNull(c.error)
        assertTrue(prompts.isEmpty())
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)

        // Exactly 0.5 SOL still prepares and signs via biometrics, without a PIN screen.
        // M-24 (merge): preparing stops at the Lightning Review screen; the biometric
        // prompt only appears after confirming it. H-08: typed tail required (new destination).
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        assertEquals(Screen.LightningReview, c.screen)
        c.chain.authorizeLightning(); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun lightningCapConstantMatchesCustodyBiometricCap() {
        // M-14: the app-level cap and the custody-level biometric cap must not drift apart.
        assertEquals(
            com.lockwallet.custody.local.UnlockedWallet.BIOMETRIC_LIGHTNING_MAX_LAMPORTS,
            LightningPolicy.MAX_LAMPORTS_PER_TRANSFER,
        )
    }

    @Test fun lightningReviewShowsDecodedOpsSimulationAndBindingHashBeforeAnyAuthorization() {
        setDeviceBiometrics(true)
        val (c, rpc, _) = newController()
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)

        // H-08 (merge): first send to this trusted address is a new destination —
        // without the typed tail the send pauses and never reaches the Review screen.
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X2, typedTail = "DBBv"); await(c)

        // M-24: preparing stops at the Review screen — nothing is authorized or sent yet.
        assertEquals(Screen.LightningReview, c.screen)
        assertEquals(0, rpc.sent.size)
        val prep = c.chain.lightningPrepared
        assertNotNull(prep)
        val info = c.chain.lightningReview
        assertNotNull(info)
        assertEquals("Envio Relâmpago", info!!.title)
        assertEquals(trusted1, prep!!.intent.counterparty)
        assertEquals(500_000_000L, prep.intent.amountUnits)

        // The review shows the same evidence as the traditional Review: decoded ops,
        // a successful simulation, the exact fee and the binding hash.
        val transfers = prep.analysis.ops.filterIsInstance<Op.SolTransfer>()
        assertEquals(1, transfers.size)
        assertEquals(trusted1, transfers.single().to.toBase58())
        assertEquals(500_000_000L, transfers.single().lamports)
        assertEquals(100_000L, prep.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports)
        assertNotNull(prep.simulation)
        assertNull(prep.simulation!!.err)
        assertTrue(prep.feeLamports!! > 0L)
        assertEquals(32, prep.messageHash.size)
        assertTrue(prep.messageHash.any { it != 0.toByte() })
        val lines = info.lines.toMap()
        assertTrue(lines["Valor"]!!.contains("SOL"))
        assertTrue(lines["Identificação"] == "Pessoal")
        assertTrue(lines.containsKey("Saldo depois"))

        // Cancelling the review discards the prepared transfer; it can never be signed afterwards.
        c.chain.cancelLightningReview()
        assertNull(c.chain.lightningPrepared)
        assertNull(c.chain.lightningReview)
        assertEquals(Screen.Home, c.screen)
        assertEquals(0, rpc.sent.size)

    }

    @Test fun untrustedAddressIsRejectedInLightningFlow() {
        setDeviceBiometrics(true)
        val (c, rpc, _) = newController()
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)

        c.chain.sendLightningSol(trusted2, "0,1", LightningMultiplier.X2); await(c)
        assertNotNull(c.error)
        assertEquals(0, rpc.sent.size)
    }

    @Test fun lightningMultiplierNeverContaminatesTraditionalSendEvenAcrossRestarts() {
        setDeviceBiometrics(true)
        val dataDir = tmp.newFolder("d-iso")
        val custodyDir = tmp.newFolder("c-iso")
        val rpc = AppFakeRpc()
        val sharedKek = SoftKek()
        val sharedBioKeys = TestBioKeyStore()
        val (c1, _, _) = newController(dataDir, custodyDir, rpc = rpc, bioKeys = sharedBioKeys, kek = sharedKek)
        onboard(c1)

        // Configure Lightning multiplier across 2x, 3x, 4x, 5x and verify Traditional Send stays at 1x (50,000).
        for (mult in LightningMultiplier.entries) {
            c1.submitPin(pin.toCharArray(), AuthPurpose.SetLightningMultiplier(mult)); await(c1)
            assertEquals(mult, c1.chain.lightningPolicy.multiplier())

            c1.chain.reviewSol(trusted1, "0,2", max = false); await(c1)
            val tradPrice = c1.chain.prepared!!.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports
            assertEquals("Traditional send contaminated at ${mult.label}", 50_000L, tradPrice)
            c1.chain.cancelReview()
        }

        // Restart controller (same directories & persisted Keystore, Lightning still set to 5x).
        val (c2, _, _) = newController(dataDir, custodyDir, rpc = rpc, bioKeys = sharedBioKeys, kek = sharedKek)
        c2.submitPin(pin.toCharArray(), null); await(c2)
        assertEquals(LightningMultiplier.X5, c2.chain.lightningPolicy.multiplier())
        c2.chain.reviewSol(trusted1, "0,2", max = false); await(c2)
        val tradAfterRestart = c2.chain.prepared!!.analysis.ops.filterIsInstance<Op.ComputeUnitPrice>().single().microLamports
        assertEquals(50_000L, tradAfterRestart)
    }

    @Test fun lightningSendFailsClosedWhenPriorityFeeOrNetworkFails() {
        setDeviceBiometrics(true)
        val (c, rpc, _) = newController()
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)

        // Priority fee query failure blocks send.
        rpc.handlers["getRecentPrioritizationFees"] = { throw RpcException(RpcException.Kind.TRANSPORT, "fee-down") }
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X4); await(c)
        assertNotNull(c.error)
        assertEquals(0, rpc.sent.size)
    }

    /**
     * H-03 (residual, expected to pass until the auth-gated signature scheme lands): code
     * running as the app UID can call the Keystore MAC key without authentication, so it can
     * write a `lightning-policy.json` that was never admin-approved (no PIN+biometria, no
     * 1 h cooldown) and the policy loads it as genuine. The MAC function below stands in for
     * the Keystore key as UID code sees it. The shipped H-03 hardening (hardware-bound key,
     * usable only while the device is unlocked on Android 15+) narrows when the key can be
     * used, but cannot stop this while the state is authenticated by a symmetric MAC.
     */
    @Test fun forgedPolicyWithKeystoreMacIsAccepted_residualH03() {
        val file = tmp.newFile("lp-forge.json").also { it.delete() }
        val key = ByteArray(32) { (it + 3).toByte() }
        val mac: (ByteArray) -> ByteArray = { d ->
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(d)
        }
        // Attacker address + cooldown anchor forged into the past: never registered by the user.
        val net0 = 1_800_000_000_000L
        val payload = """{"multiplier":"X2","addresses":[{"a":"$trusted1","l":"Atacante","t":$net0}],""" +
            """"anchor":{"net":$net0,"boot":5,"el":100000}}"""
            .toByteArray(Charsets.UTF_8)
        file.writeBytes("LWLP1\n".toByteArray(Charsets.UTF_8) + payload + mac(payload))
        val pol = LightningPolicy(file, mac)
        assertFalse("forged policy must not read as tampered", pol.isTampered())
        assertEquals(listOf(trusted1), pol.trustedAddresses().map { it.address })
        assertEquals("forged cooldown anchor must read as elapsed",
            0L, pol.remainingCooldownMs(net0 + 2 * 3_600_000L, 5, 100_000L + 2 * 3_600_000L))
    }
    // H-07: dual-RPC verification in Envio Relâmpago.
    @Test fun lightningSendBlockedWhenDestinationCannotBeCrossChecked() {
        setDeviceBiometrics(true)
        val inner = AppFakeRpc()
        val secondary = SecondaryDownRpc(inner)
        val (c, rpc, _) = newController(rpc = inner, transport = secondary)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertEquals(1, c.chain.lightningPolicy.trustedAddresses().size)

        // Secondary drops mid-session: balance AND destination fall back to a single RPC. The
        // DEST_EXECUTABLE gate cannot be trusted on one source, so the send must be refused before
        // any prepare — and nothing may be signed or broadcast.
        secondary.down = true
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertEquals(S.LIGHTNING_DEST_UNVERIFIED, c.error)
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)
        assertNull(c.chain.lightningVerifiedWarning)
    }

    @Test fun lightningSendWarnsButProceedsWithCustomPrimary() {
        setDeviceBiometrics(true)
        var bioOk = true
        val (c, rpc, _) = newController(bioAllowed = { bioOk })
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)

        // Custom primary: both RPCs still answer and cross-check, but the user is warned exactly
        // like the traditional send — and the warning must be inside the biometric prompt,
        // in addition to the Lightning Review (M-24).
        c.chain.saveEndpoints("https://rpc.example.com"); await(c)
        assertNull(c.error)
        // H-08 (merge): typed tail required (new destination); M-24: the prompt only
        // appears after confirming the Review.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        val warning = c.chain.lightningVerifiedWarning
        assertNotNull("single-source warning must be set with a custom primary", warning)
        c.chain.authorizeLightning(); await(c)
        assertTrue(c.lastLightningPromptContext?.second?.contains(warning!!) == true)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun lightningSendCrossCheckedHasNoWarning() {
        setDeviceBiometrics(true)
        var bioOk = true
        val (c, rpc, _) = newController(bioAllowed = { bioOk })
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        // H-08 (merge): typed tail required (new destination); M-24: the send only
        // completes after confirming the Review.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        assertNull(c.chain.lightningVerifiedWarning)
        c.chain.authorizeLightning(); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }
    /**
     * M-12: if the vault locks while the Lightning prepare is suspended on a slow RPC
     * (onStop -> lockNow), the resumed coroutine must NOT create a new lightningPrepared
     * nor fire the biometric prompt over the lock screen. Nothing is signed or sent.
     */
    @Test fun lightningSendAbortsWhenVaultLocksDuringPrepare() {
        setDeviceBiometrics(true)
        val prompts = mutableListOf<String>()
        val (c, rpc, _) = newController(bioPrompts = prompts)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertTrue(c.lightningBiometricReady)

        // Stall prepare inside getLatestBlockhash so the test can lock the vault mid-flight.
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rpc.handlers["getLatestBlockhash"] = {
            entered.countDown()
            release.await(15, TimeUnit.SECONDS)
            """{"context":{"slot":1},"value":{"blockhash":"4uhcVJyU9pJkvQyS88uRDiswHXSCkY3zQawwpjk2NsNY","lastValidBlockHeight":250}}"""
        }
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X3)
        assertTrue("prepare never reached the RPC", entered.await(10, TimeUnit.SECONDS))

        // App goes to background mid-prepare: the vault must lock.
        c.onStop()
        assertTrue(c.locked)
        assertTrue(c.screen is Screen.Lock)

        release.countDown()
        await(c)

        // The biometric prompt must never have fired over the lock screen, and nothing
        // was prepared, signed or sent.
        assertTrue("biometric prompt fired after lock: $prompts", prompts.isEmpty())
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)
        assertNull(c.chain.lightningSelectedDest)
        assertNull(c.chain.lightningEstimatedBudget)
        assertTrue(c.locked)
        assertEquals("Sessão encerrada por segurança. Confirme de novo.", c.error)
    }

    /**
     * M-12, first suspension window: a lock during the balance/budget reads (before prepare
     * even starts) must abort the send the same way — no prepared state, no prompt, no send.
     */
    @Test fun lightningSendAbortsWhenVaultLocksDuringBalanceFetch() {
        setDeviceBiometrics(true)
        val prompts = mutableListOf<String>()
        val (c, rpc, _) = newController(bioPrompts = prompts)
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Pessoal")); await(c)
        assertTrue(c.lightningBiometricReady)

        // Stall the first net {} block inside getRecentPrioritizationFees (lightningBudgetFor).
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rpc.handlers["getRecentPrioritizationFees"] = {
            entered.countDown()
            release.await(15, TimeUnit.SECONDS)
            """[{"slot":1,"prioritizationFee":0},{"slot":2,"prioritizationFee":50000}]"""
        }
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X3)
        assertTrue("budget fetch never reached the RPC", entered.await(10, TimeUnit.SECONDS))

        c.onStop()
        assertTrue(c.locked)

        release.countDown()
        await(c)

        assertTrue("biometric prompt fired after lock: $prompts", prompts.isEmpty())
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)
        assertNull(c.chain.lightningSelectedDest)
        assertNull(c.chain.lightningEstimatedBudget)
        assertTrue(c.locked)
        assertEquals("Sessão encerrada por segurança. Confirme de novo.", c.error)
    }
}

/** H-07 test double: delegates to [AppFakeRpc] but can drop the secondary endpoint (publicnode) on demand. */
private class SecondaryDownRpc(private val inner: AppFakeRpc) : RpcTransport {
    @Volatile var down = false
    override fun post(url: String, body: String, maxBytes: Int): String {
        if (down && url.contains("publicnode")) throw RpcException(RpcException.Kind.TRANSPORT, "secondary down")
        return inner.post(url, body, maxBytes)
    }
}
