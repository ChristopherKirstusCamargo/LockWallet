package com.lockwallet.app

import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import java.util.Random

/**
 * H-08 regression: Envio Relâmpago applies the same destination defences as a normal send —
 * lookalike warning, new-destination acknowledgement and the typed tail — and a lookalike of a
 * known address can never be registered as a trusted address.
 */
@RunWith(RobolectricTestRunner::class)
class LightningDestinationDefencesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"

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

    /** PIN-only device: every Relâmpago transfer goes through the PIN screen (keeps the test free of biometrics). */
    private fun newController(
        dataDir: File = tmp.newFolder("app-data"),
        custodyDir: File = tmp.newFolder("custody-data"),
        clock: Clock = Clock(),
        rpc: AppFakeRpc = AppFakeRpc(),
    ): Triple<AppController, AppFakeRpc, LocalSecureProvider> {
        setDeviceBiometrics(false)
        val p = LocalSecureProvider(custodyDir, SoftKek(), clock, bioKeys = null)
        val c = AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL },
            PriceService(emptyList(), { 0L }),
            { _, _ -> true },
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

    private fun registerTrusted(c: AppController, address: String, label: String = "Pessoal") {
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(address, label)); await(c)
        assertNotNull(c.chain.lightningPolicy.trustedAddress(address))
    }

    private fun submitLightningPin(c: AppController) {
        // M-24: the Lightning Review screen comes first; confirming it leads to the PIN prompt.
        c.chain.authorizeLightning(); await(c)
        assertEquals(Screen.Authorize(AuthPurpose.LightningSign(c.chain.wallet()!!.id)), c.screen)
        c.submitPin(pin.toCharArray(), AuthPurpose.LightningSign(c.chain.wallet()!!.id)); await(c)
    }

    /** A lookalike of [real]: same first 4 and last 4 characters, random middle, valid canonical Base58. */
    private fun lookalikeOf(real: String): String {
        val r = Random(1234L)
        val b58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        var fake: String
        do {
            fake = real.take(4) + (1..(real.length - 8)).map { b58[r.nextInt(b58.length)] }.joinToString("") + real.takeLast(4)
        } while (fake == real || SolanaPublicKey.fromBase58OrNull(fake)?.toBase58() != fake)
        return fake
    }

    @Test fun firstSendToNewTrustedAddressPausesForTypedTail() {
        val (c, rpc, _) = newController()
        onboard(c)
        registerTrusted(c, trusted1)

        // No confirmation: the send pauses — nothing prepared, nothing sent, no error.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)
        assertNull(c.error)
        assertEquals(trusted1, c.chain.lightningDestChecksAddress)
        assertEquals("DBBv", c.chain.lightningDestSuffix)
        assertNull(c.chain.lightningDestAck) // the typed tail replaces the tick box, as on Review
        assertTrue(c.chain.lightningDestWarnings.isEmpty())

        // Wrong tail: still paused.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "XXXX"); await(c)
        assertEquals(0, rpc.sent.size)
        assertNull(c.chain.lightningPrepared)

        // Right tail: reaches the PIN screen, and the PIN completes the send.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        submitLightningPin(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun secondSendToSameAddressNeedsNoConfirmation() {
        val (c, rpc, _) = newController()
        onboard(c)
        registerTrusted(c, trusted1)

        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        submitLightningPin(c)
        assertEquals(1, rpc.sent.distinct().size)

        // The address is now a known recipient: no tail, no acknowledgement, no warning.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertNull(c.chain.lightningDestSuffix)
        assertNull(c.chain.lightningDestAck)
        assertTrue(c.chain.lightningDestWarnings.isEmpty())
        submitLightningPin(c)
        assertEquals(2, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun lookalikeAddressCannotBeRegisteredAsTrusted() {
        val (c, rpc, _) = newController()
        onboard(c)
        val me = c.chain.wallet()!!.address.toBase58()
        val fake = lookalikeOf(me)

        c.requestAddLightningAddress(fake, "Golpe"); await(c)
        assertNotNull(c.error)
        // The refusal names the imitated address (locale-independent part of the warning).
        assertTrue(c.error!!.contains(me))
        assertTrue(c.chain.lightningPolicy.trustedAddresses().isEmpty())
        assertEquals(0, rpc.sent.size)
    }

    @Test fun lookalikeOfAContactWarnsAndRequiresAcknowledgement() {
        val (c, rpc, _) = newController()
        onboard(c)
        registerTrusted(c, trusted1)
        val w = c.chain.wallet()!!

        // First send (with the tail) makes trusted1 a known recipient.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        submitLightningPin(c)
        assertEquals(1, rpc.sent.distinct().size)

        // A contact that imitates the trusted address appears afterwards (the planting step the
        // registration block cannot catch: the contact is added after the address was trusted).
        val fake = lookalikeOf(trusted1)
        c.chain.policy.addContact(fake, "Golpe", rpc.blockTimeSec * 1000L)

        // Direct check: warning + acknowledgement, no tail (the destination itself is known).
        val (warnings, ack, suffix) = c.chain.lightningProtections(
            SolanaPublicKey.fromBase58(trusted1), w, rpc.blockTimeSec * 1000L,
        )
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains(fake))
        assertEquals(warnings.single(), ack)
        assertNull(suffix)

        // End to end: without the acknowledgement the send pauses; with it, it proceeds.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2); await(c)
        assertEquals(1, rpc.sent.distinct().size)
        assertNull(c.chain.lightningPrepared)
        assertNotNull(c.chain.lightningDestAck)
        assertTrue(c.chain.lightningDestAck!!.contains(fake))
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, acked = true); await(c)
        submitLightningPin(c)
        assertEquals(2, rpc.sent.distinct().size)
        assertTrue(c.screen is Screen.TxStatus)
    }

    @Test fun knownCleanDestinationHasNoDefences() {
        val (c, rpc, _) = newController()
        onboard(c)
        registerTrusted(c, trusted1)
        val w = c.chain.wallet()!!

        // Before any send the destination is new: typed tail (the tail replaces the tick box).
        val (warningsBefore, ackBefore, suffixBefore) = c.chain.lightningProtections(
            SolanaPublicKey.fromBase58(trusted1), w, rpc.blockTimeSec * 1000L,
        )
        assertTrue(warningsBefore.isEmpty())
        assertNull(ackBefore)
        assertEquals("DBBv", suffixBefore)

        // After one completed send it is known and clean: no warning, no acknowledgement, no tail.
        c.chain.sendLightningSol(trusted1, "0,1", LightningMultiplier.X2, typedTail = "DBBv"); await(c)
        submitLightningPin(c)
        assertEquals(1, rpc.sent.distinct().size)
        val (warningsAfter, ackAfter, suffixAfter) = c.chain.lightningProtections(
            SolanaPublicKey.fromBase58(trusted1), w, rpc.blockTimeSec * 1000L,
        )
        assertTrue(warningsAfter.isEmpty())
        assertNull(ackAfter)
        assertNull(suffixAfter)
    }
}
