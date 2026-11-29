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
            transport = rpc,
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
        bioOk = false
        prompts.clear()
        c.chain.sendLightningSol(trusted1, "0,75", LightningMultiplier.X3); await(c)
        assertTrue(prompts.isNotEmpty())
        assertEquals(0, rpc.sent.size)
        assertEquals(S.BIO_CANCELLED, c.error)

        // Confirm with biometric -> signs and broadcasts without requiring PIN screen!
        bioOk = true
        c.chain.sendLightningSol(trusted1, "0,75", LightningMultiplier.X3); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
        val msgBytes = WireTransaction.split(Base64.getDecoder().decode(rpc.sent.first())).second
        val analysis = TransactionAnalyzer.analyze(msgBytes, me)
        val transfer = analysis.ops.filterIsInstance<Op.SolTransfer>().single()
        assertEquals(trusted1, transfer.to.toBase58())
        assertEquals(750_000_000L, transfer.lamports)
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

        // At 0.5 SOL, prepares and requires PIN screen (AuthPurpose.LightningSign).
        c.chain.sendLightningSol(trusted1, "0,5", LightningMultiplier.X2); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        assertEquals(0, rpc.sent.size)

        // Enter PIN -> broadcasts.
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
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
}
