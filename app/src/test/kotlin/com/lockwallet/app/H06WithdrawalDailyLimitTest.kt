package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.app.ui.S
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * H-06 regressions (auditoria 5.12.0): the confidential withdrawal (`withdraw_sol`) to ANY wallet
 * held in the app was exempt from the daily limit — `privacyCounts` returned `false` for every
 * address in `ownAddresses`, so `policy.check` received `0L` (no limit verdict) and nothing was
 * recorded as spent. Importing the attacker's wallet annulled the limit for the whole confidential
 * balance (and, via a prior deposit, for public SOL converted to it). The allowlist was bypassed
 * in the same step, and `isNewDestination` dispensed the acknowledgement and the typed tail for
 * any own address.
 *
 * The fix narrows the exemption to the single return address — the active wallet's own address
 * (the wallet that owns the confidential balance) — and every other own wallet now counts in
 * full, is recorded, must be a matured contact in allowlist mode, and demands ack + tail.
 * `deposit_sol` stays exempt by design (not a loss) and importing a wallet still requires the
 * vault PIN (unchanged flow, `AuthPurpose.SealDraft`).
 *
 * Every test here fails on the pre-fix code and passes with the fix. The native privacy session
 * is not involved: the limit/allowlist/confirmation decisions under test are the pure functions
 * the withdrawal path consults before any native call.
 */
@RunWith(RobolectricTestRunner::class)
class H06WithdrawalDailyLimitTest {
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

    /** Second wallet in the same app — the stand-in for an attacker's imported wallet. */
    private fun addSecondWallet(c: AppController) {
        c.startFlow(FlowMode.CREATE)
        c.draft!!.words = 12
        c.generatePhrase(); c.await()
        c.beginQuiz(); c.await()
        val m = c.draft!!.material!!
        for (q in c.draft!!.quiz) assertEquals(1, q.options.count { m.isWordAt(q.position, it) })
        c.quizPassed()
        c.submitName("Segunda")
        assertTrue("second wallet seals behind the vault PIN", c.screen is Screen.Authorize)
        c.submitPin(pin.toCharArray(), AuthPurpose.SealDraft); c.await()
        assertEquals(2, c.wallets.size)
    }

    private fun AppController.await() {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(30)
        while (busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", !busy)
    }

    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private fun networkNowMs(): Long = rpc.blockTimeSec * 1000

    /** Restored wallet = active; second wallet = the "other own wallet". Returns the pair. */
    private fun twoWallets(c: AppController): Pair<String, String> {
        restore(c)
        val first = c.chain.wallet()!!
        addSecondWallet(c)
        val second = c.wallets.single { it.id != first.id }
        c.chain.select(first.id) // pin the active wallet to the restored one
        assertEquals("active wallet is the restored one", first.id, c.chain.wallet()!!.id)
        return first.address.toBase58() to second.address.toBase58()
    }

    // ------------------------------------------------------------------ daily-limit counting

    /** The core of H-06: a withdrawal to another wallet held in the app must count. */
    @Test fun withdrawalToAnotherOwnWalletCountsAgainstDailyLimit() {
        val c = controller()
        val (first, second) = twoWallets(c)
        assertTrue("H-06: withdraw to another own wallet counts", c.chain.privacyCounts("withdraw_sol", second))
        assertFalse("return to the active wallet stays exempt", c.chain.privacyCounts("withdraw_sol", first))
        assertTrue("H-06: null counterparty counts (fail-closed)", c.chain.privacyCounts("withdraw_sol", null))
        assertFalse("deposit_sol stays exempt by design (not a loss)", c.chain.privacyCounts("deposit_sol", second))
        assertFalse("deposit_sol stays exempt by design (not a loss)", c.chain.privacyCounts("deposit_sol", first))
        assertTrue("transfer_sol always counts", c.chain.privacyCounts("transfer_sol", second))
    }

    /** The exemption is exactly the active wallet's address — nothing else. */
    @Test fun privacyReturnAddressIsOnlyTheActiveWallet() {
        val c = controller()
        val (first, second) = twoWallets(c)
        assertEquals(first, c.chain.privacyReturnAddress())
        assertTrue("the second wallet is NOT the return address", second != c.chain.privacyReturnAddress())
    }

    /** End-to-end through the policy: with 0,1 SOL left of a 1 SOL limit, a 0,2 SOL withdrawal to
     *  the second own wallet is blocked — the amount the fixed code passes is the full amount,
     *  not 0L (pre-fix the check received 0L and always allowed). */
    @Test fun withdrawalToAnotherOwnWalletIsBlockedByDailyLimit() {
        val c = controller()
        val (first, second) = twoWallets(c)
        val now = networkNowMs()
        c.chain.policy.requestLimit(1_000_000_000L, now) // 1 SOL daily limit
        c.chain.policy.recordSpend(900_000_000L, now)    // 0,9 SOL already spent today
        val ownReturn = setOfNotNull(c.chain.privacyReturnAddress())
        // The fixed wiring passes the full amount for the second wallet…
        assertTrue(c.chain.privacyCounts("withdraw_sol", second))
        assertTrue("H-06: 0,2 SOL to the second own wallet exceeds the 0,1 SOL left",
            c.chain.policy.check(second, 200_000_000L, now, ownReturn) is SendPolicy.Verdict.Blocked)
        // …and 0L for the return to the active wallet (still allowed — the normal way out).
        assertFalse(c.chain.privacyCounts("withdraw_sol", first))
        assertTrue("return to the active wallet is not limit-blocked",
            c.chain.policy.check(first, 0L, now, ownReturn) is SendPolicy.Verdict.Allowed)
        // Contrast: the pre-fix 0L amount would have allowed the second wallet too.
        assertTrue("0L always passes the limit — that was the hole",
            c.chain.policy.check(second, 0L, now, ownReturn) is SendPolicy.Verdict.Allowed)
    }

    /** Allowlist mode: the second own wallet is no longer "own" for the withdrawal check — it
     *  must be a matured contact; only the return address is exempt. */
    @Test fun withdrawalToAnotherOwnWalletBlockedInAllowlistMode() {
        val c = controller()
        val (first, second) = twoWallets(c)
        val now = networkNowMs()
        c.chain.policy.enableAllowlist()
        val ownReturn = setOfNotNull(c.chain.privacyReturnAddress())
        assertTrue("H-06: second own wallet needs a matured contact in allowlist mode",
            c.chain.policy.check(second, 100_000_000L, now, ownReturn) is SendPolicy.Verdict.Blocked)
        assertTrue("return to the active wallet stays allowed in allowlist mode",
            c.chain.policy.check(first, 0L, now, ownReturn) is SendPolicy.Verdict.Allowed)
        // Contrast: the pre-fix own-set (every wallet) let the second wallet straight through.
        assertTrue("with every wallet in the own-set the allowlist was bypassed",
            c.chain.policy.check(second, 100_000_000L, now, setOf(first, second)) is SendPolicy.Verdict.Allowed)
    }

    // ------------------------------------------------------------------ destination confirmation

    /** Withdrawing to another wallet held in the app now demands ack + typed tail. */
    @Test fun withdrawalToAnotherOwnWalletDemandsAckAndTail() {
        val c = controller()
        val (first, second) = twoWallets(c)
        val w = c.chain.wallet()!!
        val to = SolanaPublicKey.fromBase58OrNull(second)!!
        val (_, ack, suffix) = c.chain.withdrawProtections(to, w, networkNowMs())
        assertEquals("H-06: another own wallet is a new destination", S.ACK_NEW_RECIPIENT, ack)
        assertEquals("H-06: another own wallet demands the typed tail", second.takeLast(4), suffix)
        // The return to the active wallet stays frictionless (the normal way to leave the pool).
        val (warnings, ackOwn, suffixOwn) = c.chain.withdrawProtections(w.address, w, networkNowMs())
        assertNull("own address: no acknowledgement", ackOwn)
        assertNull("own address: no typed tail", suffixOwn)
        assertTrue(warnings.isEmpty())
        assertEquals(first, w.address.toBase58())
    }
}
