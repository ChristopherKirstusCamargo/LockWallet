package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.policy.Lookalike
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.contactChipLabel
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.core.solana.SolanaPublicKey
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

/**
 * V-02 CTSW / V-17 WDLQ regressions (red team 5.6.0, report Ataques_Aprovados_LockWallet_v5.6.0.pdf).
 *
 * V-02 CTSW (nota 7,2): someone with brief access to an unlocked wallet (a biometric view session is
 * enough) could remove and recreate a contact under a trusted name with the attacker's address; the
 * send review then skipped the typed-tail confirmation because "a contact is a known address".
 *
 * V-17 WDLQ (nota 4,8): the confidential withdrawal (withdraw_sol) ran only the daily-limit /
 * contacts-only verdict — no lookalike warning, no new-destination acknowledgement, no typed tail —
 * even though the Help text promised the tail as the defence against clipboard swaps.
 *
 * Every test here fails on the pre-5.8.0 code and passes with the fixes.
 */
@RunWith(RobolectricTestRunner::class)
class ContactSwapRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val rpc = AppFakeRpc()

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = rpc, dataDir = tmp.newFolder()).also { it.start() }
    }

    private fun restore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.await()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("").toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.await()
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val dest = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val other = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"

    private fun networkNowMs(): Long = rpc.blockTimeSec * 1000

    // ------------------------------------------------------------------ V-02 CTSW: PIN on contact edits

    /** Creating a contact must stop on the Authorize (PIN) screen: nothing is saved before the PIN. */
    @Test fun addingAContactRequiresThePinAndSavesNothingBeforeIt() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        assertTrue("the request must land on the PIN screen", c.screen is Screen.Authorize)
        assertNull("nothing saved before the PIN", c.chain.policy.contact(dest))
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertEquals("Corretora", c.chain.policy.contact(dest)?.name)
        assertEquals(Screen.Contacts, c.screen)
    }

    /** A biometric view session (or any unlocked moment) cannot rename a contact to re-arm a trap. */
    @Test fun renamingAContactRequiresThePinAndReArmsTheFreshnessWindow() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        // Age the contact past 24 h so the review treats it as known…
        rpc.blockTimeSec += 24 * 3600 + 60
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals("aged contact: no typed tail", null, c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
        // …then rename it: the PIN is required AND the rename re-arms the 24 h freshness.
        rpc.blockTimeSec += 60
        c.chain.requestRenameContact(dest, "Corretora 2"); c.await()
        assertTrue("rename must land on the PIN screen", c.screen is Screen.Authorize)
        assertEquals("nothing renamed before the PIN", "Corretora", c.chain.policy.contact(dest)?.name)
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertEquals("Corretora 2", c.chain.policy.contact(dest)?.name)
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertNotNull("V-02 CTSW: a renamed contact is fresh again — tail required", c.chain.review!!.ackText)
        assertEquals("V-02 CTSW: the typed tail is back", dest.takeLast(4), c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
        // After another 24 h the contact is known again.
        rpc.blockTimeSec += 24 * 3600 + 60
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals(null, c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
    }

    /** Removing a contact also requires the PIN. */
    @Test fun removingAContactRequiresThePin() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        c.chain.requestRemoveContact(dest); c.await()
        assertTrue("removal must land on the PIN screen", c.screen is Screen.Authorize)
        assertNotNull("nothing removed before the PIN", c.chain.policy.contact(dest))
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertNull("removed after the PIN", c.chain.policy.contact(dest))
    }

    /** M-26 (partial): removing a contact also drops it from the recipient history, so the next send
     *  to that address demands the typed tail again instead of trusting it forever. */
    @Test fun removingAContactRestoresTheTypedTailConfirmation() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        // Age the contact past 24 h and mark the address as a known recipient (as a past send would).
        rpc.blockTimeSec += 24 * 3600 + 60
        c.prefs.recipients = setOf(dest)
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals("aged contact + known recipient: no tail", null, c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
        // Remove the contact: the recipient history must go with it.
        c.chain.requestRemoveContact(dest); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        assertNull("contact removed", c.chain.policy.contact(dest))
        assertFalse("recipient history dropped with the contact", dest in c.prefs.recipients)
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals("removed contact: the typed tail is back", dest.takeLast(4), c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
    }

    // ------------------------------------------------------------------ V-02 CTSW: fresh contact ≠ known

    /** The core scenario: a just-created contact still demands the typed tail on the first send. */
    @Test fun freshContactStillRequiresTheTypedTailOnFirstSend() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        // Allowlist OFF: the only barrier left is the review itself.
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals(Screen.Review, c.screen)
        assertEquals("V-02 CTSW: fresh contact demands the tail", dest.takeLast(4), c.chain.review!!.confirmSuffix)
        assertNotNull("V-02 CTSW: fresh contact demands the acknowledgement", c.chain.review!!.ackText)
        assertTrue("the review still names the contact", c.chain.review!!.lines.any { it == ("Contato" to "Corretora") })
        c.chain.cancelReview()
        // Once the 24 h window passes, the contact is a trusted destination again.
        rpc.blockTimeSec += 24 * 3600 + 60
        c.chain.reviewSol(dest, "0,1", false); c.await()
        assertEquals("aged contact: no tail", null, c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
    }

    /** The swapped-contact trap exactly as the red team built it: same name, someone else's address. */
    @Test fun recreatedContactWithTheSameNameStillDemandsTheTail() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        rpc.blockTimeSec += 24 * 3600 + 60 // trusted for a day
        // The attacker (or the user's own mistake) registers another address under the same name.
        c.chain.requestRemoveContact(dest); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        c.chain.requestAddContact(other, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        c.chain.reviewSol(other, "0,1", false); c.await()
        assertEquals("V-02 CTSW: the replacement contact is fresh — tail required", other.takeLast(4), c.chain.review!!.confirmSuffix)
        c.chain.cancelReview()
    }

    /** Chips never show a bare name: the abbreviated address rides along (V-02, third layer). */
    @Test fun contactChipsShowNameAndAbbreviatedAddress() {
        val label = contactChipLabel("Corretora", dest)
        assertTrue("label carries the name", label.startsWith("Corretora"))
        assertTrue("label carries the abbreviated address (" + label + ")", label.endsWith(dest.takeLast(4)))
        assertTrue("label has an address part", label.contains("…" + dest.takeLast(4)))
        // Long names are truncated so the address never falls off the chip.
        val long = contactChipLabel("Corretora Com Nome Muito Comprido", dest)
        assertTrue(long.length <= 13 + 3 + (4 + 1 + 4))
    }

    // ------------------------------------------------------------------ V-17 WDLQ: withdrawal protections

    /** The withdrawal to a never-used third-party address now runs the full destination defence. */
    @Test fun confidentialWithdrawalToANewAddressDemandsAckAndTail() {
        val c = controller(); restore(c)
        val w = c.chain.wallet()!!
        val to = SolanaPublicKey.fromBase58OrNull(dest)!!
        val (warnings, ack, suffix) = c.chain.withdrawProtections(to, w, networkNowMs())
        assertEquals("V-17 WDLQ: the withdrawal acknowledges a new destination", S.ACK_NEW_RECIPIENT, ack)
        assertEquals("V-17 WDLQ: the withdrawal demands the typed tail", dest.takeLast(4), suffix)
        assertTrue("no lookalike warning for an unrelated destination", warnings.isEmpty())
    }

    /** Withdrawing back to one's own wallet stays frictionless (the normal way to leave the pool). */
    @Test fun confidentialWithdrawalToOwnWalletNeedsNoConfirmation() {
        val c = controller(); restore(c)
        val w = c.chain.wallet()!!
        val (warnings, ack, suffix) = c.chain.withdrawProtections(w.address, w, networkNowMs())
        assertNull("own address: no acknowledgement", ack)
        assertNull("own address: no typed tail", suffix)
        assertTrue(warnings.isEmpty())
    }

    /** A destination already used (or a contact older than 24 h) withdraws without the tail. */
    @Test fun agedContactWithdrawalNeedsNoTail() {
        val c = controller(); restore(c)
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        rpc.blockTimeSec += 24 * 3600 + 60
        val w = c.chain.wallet()!!
        val to = SolanaPublicKey.fromBase58OrNull(dest)!!
        val (_, ack, suffix) = c.chain.withdrawProtections(to, w, networkNowMs())
        assertNull("aged contact: no acknowledgement", ack)
        assertNull("aged contact: no typed tail", suffix)
    }

    /** A poisoned (lookalike) withdrawal destination is warned exactly like a normal send. */
    @Test fun poisonedWithdrawalDestinationIsWarned() {
        val c = controller(); restore(c)
        val w = c.chain.wallet()!!
        // Vanity "poison" address built the way attackers build them: same first 4 / last 5 characters as
        // the victim's own (known) address, random middle, same length (mirrors AddressPoisoningTest).
        val real = w.address.toBase58()
        val b58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        val r = java.util.Random(42)
        var poisoned: String
        do {
            val middle = (1 until real.length - 9).map { b58[r.nextInt(b58.length)] }.joinToString("")
            poisoned = real.take(4) + middle + real.takeLast(5)
        } while (poisoned == real || SolanaPublicKey.fromBase58OrNull(poisoned) == null)
        val to = SolanaPublicKey.fromBase58OrNull(poisoned)!!
        val (warnings, _, _) = c.chain.withdrawProtections(to, w, networkNowMs())
        assertTrue("V-17 WDLQ: the lookalike warning fires on the withdrawal path", warnings.isNotEmpty())
        // Sanity: the fake really is a lookalike of the real address.
        assertTrue(Lookalike.similar(poisoned, real))
        assertFalse(poisoned == real)
    }

    /** Without a verified network clock the withdrawal fails closed (keeps the confirmation). */
    @Test fun withdrawalWithoutNetworkClockFailsClosed() {
        val c = controller(); restore(c)
        val w = c.chain.wallet()!!
        c.chain.requestAddContact(dest, "Corretora"); c.await()
        c.submitPin(pin.toCharArray(), (c.screen as Screen.Authorize).purpose); c.await()
        rpc.blockTimeSec += 24 * 3600 + 60
        val to = SolanaPublicKey.fromBase58OrNull(dest)!!
        val (_, ack, suffix) = c.chain.withdrawProtections(to, w, null)
        assertEquals("no verified clock: the aged contact is still treated as new", S.ACK_NEW_RECIPIENT, ack)
        assertEquals("no verified clock: the typed tail stays", dest.takeLast(4), suffix)
    }
}
