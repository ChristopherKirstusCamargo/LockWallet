package com.lockwallet.app

import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.app.policy.SendPolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Pure rules of the optional send protections (Ajustes > Segurança). */
@RunWith(RobolectricTestRunner::class)
class SendPolicyTest {
    private class Mem : SendPolicy.Store {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    }
    private val day = SendPolicy.COOLDOWN_MS
    private val t0 = 1_800_000_000_000L
    private val a = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
    private val b = "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU"

    @Test fun defaultsAreOpenWithNewAddressConfirmationOn() {
        val p = SendPolicy(Mem())
        assertFalse(p.allowlistOnly); assertEquals(0L, p.dailyLimitLamports); assertTrue(p.confirmNewAddress)
        assertEquals(Verdict.Allowed, p.check(a, 10_000_000_000L, t0, emptySet()))
        assertNull(p.remaining(t0))
    }

    @Test fun allowlistAllowsOwnWalletsAndMatureContactsOnly() {
        val p = SendPolicy(Mem())
        p.enableAllowlist()
        assertTrue(p.check(a, 1, t0, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.check(a, 1, t0, setOf(a)))           // own account
        p.addContact(a, "Corretora", t0)
        assertTrue(p.check(a, 1, t0 + day - 1, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.check(a, 1, t0 + day, emptySet()))
        p.removeContact(a)
        assertTrue(p.check(a, 1, t0 + day, emptySet()) is Verdict.Blocked)
    }

    @Test fun turningAllowlistOffIsDeferredAndCancellable() {
        val p = SendPolicy(Mem())
        p.enableAllowlist()
        assertEquals(t0 + day, p.requestAllowlistOff(t0))
        p.settle(t0 + day - 1); assertTrue(p.allowlistOnly)
        p.cancelPending(); p.settle(t0 + 2 * day); assertTrue(p.allowlistOnly)
        p.requestAllowlistOff(t0); p.settle(t0 + day); assertFalse(p.allowlistOnly)
    }

    @Test fun reEnablingAllowlistCancelsAPendingDisable() {
        val p = SendPolicy(Mem())
        p.enableAllowlist(); p.requestAllowlistOff(t0); p.enableAllowlist()
        assertNull(p.pending())
        p.settle(t0 + 2 * day); assertTrue(p.allowlistOnly)
    }

    @Test fun secondLooseningOfAnotherKindIsRefusedInsteadOfSilentlyDiscardingTheFirst() {
        // L-24: one pending slot. A limit raise dropped without a word when allowlist-off is requested next
        // (or vice-versa) is refused; the user cancels the pending change first ("Cancelar alteração agendada").
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        p.enableAllowlist()
        assertEquals(t0 + day, p.requestLimit(9_000_000_000L, t0))
        val refused = runCatching { p.requestAllowlistOff(t0) }
        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is IllegalStateException)
        assertEquals(SendPolicy.Kind.LIMIT_CHANGE, p.pending()?.kind) // the first request survives intact
        assertEquals(9_000_000_000L, p.pending()?.value)
        assertEquals(t0 + day, p.pending()?.effectiveAtMs)

        val q = SendPolicy(Mem())
        q.requestLimit(5_000_000_000L, t0)
        q.enableAllowlist()
        assertEquals(t0 + day, q.requestAllowlistOff(t0))
        assertTrue(runCatching { q.requestLimit(9_000_000_000L, t0) }.isFailure)
        assertEquals(SendPolicy.Kind.ALLOWLIST_OFF, q.pending()?.kind)
    }

    @Test fun reSavingTheCurrentLimitCancelsAPendingRaise() {
        // L-24: re-affirming the current limit annuls a pending raise instead of letting it apply 24 h later
        // after the user judged it cancelled.
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        assertEquals(t0 + day, p.requestLimit(9_000_000_000L, t0))
        assertEquals(t0, p.requestLimit(5_000_000_000L, t0))
        assertNull(p.pending())
        assertEquals(5_000_000_000L, p.dailyLimitLamports)
        p.settle(t0 + 2 * day)
        assertEquals(5_000_000_000L, p.dailyLimitLamports)
    }

    @Test fun sameKindReRequestStillReplacesThePendingChange() {
        // Preserved specified behaviour (SendCooldownBypassTest "raise-twice"/"re-request"): the newest request
        // of the same kind counts and restarts the clock. Only a *different* kind is refused (test above).
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        assertEquals(t0 + day, p.requestLimit(9_000_000_000L, t0))
        assertEquals(t0 + day / 2 + day, p.requestLimit(10_000_000_000L, t0 + day / 2))
        assertEquals(10_000_000_000L, p.pending()?.value)
        assertEquals(t0 + day / 2 + day, p.pending()?.effectiveAtMs)
    }

    @Test fun limitLowersNowRaisesLaterAndCountsARollingWindow() {
        val p = SendPolicy(Mem())
        assertEquals(t0, p.requestLimit(5_000_000_000L, t0))               // enabling: immediate
        assertFalse(p.limitChangeLoosens(1_000_000_000L))
        assertTrue(p.limitChangeLoosens(9_000_000_000L))
        assertTrue(p.limitChangeLoosens(0L))
        p.recordSpend(3_000_000_000L, t0)
        assertEquals(2_000_000_000L, p.remaining(t0 + 1))
        val v = p.check(b, 2_500_000_000L, t0 + 1, emptySet())
        assertEquals(Verdict.Blocked(SendPolicy.LIMIT_PREFIX + 2_000_000_000L), v)
        assertEquals(Verdict.Allowed, p.check(b, 2_000_000_000L, t0 + 1, emptySet()))
        // 24 h later the earlier send leaves the window.
        assertEquals(Verdict.Allowed, p.check(b, 5_000_000_000L, t0 + day, emptySet()))
        // Raising waits; lowering is immediate and drops a pending raise.
        assertEquals(t0 + day, p.requestLimit(9_000_000_000L, t0))
        assertEquals(5_000_000_000L, p.dailyLimitLamports)
        p.requestLimit(1_000_000_000L, t0)
        assertEquals(1_000_000_000L, p.dailyLimitLamports); assertNull(p.pending())
        p.requestLimit(0L, t0); p.settle(t0 + day)
        assertEquals(0L, p.dailyLimitLamports)
    }

    // M-15: token sends have their own per-mint daily cap in native units; the SOL limit never covered them.
    private val usdc = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val usdt = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"

    @Test fun tokensAreBlockedWithoutAPerMintCapWhileTheSolLimitIsOn() {
        val p = SendPolicy(Mem())
        // No SOL limit: the token cap is inactive; token sends follow the allowlist only, as before.
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 1_000_000L, t0, emptySet()))
        assertNull(p.tokenRemaining(usdc, t0))
        // With a SOL daily limit on, a mint with no cap set has no allowance: blocked, nothing spent.
        p.requestLimit(1L, t0)
        val v = p.checkToken(a, usdc, 1L, t0, emptySet())
        assertTrue(v is Verdict.Blocked && v.reason.startsWith(SendPolicy.TOKEN_LIMIT_PREFIX))
        assertEquals(0L, p.tokenSpentInWindow(usdc, t0))
        // The allowlist still applies to tokens.
        p.enableAllowlist()
        assertTrue(p.checkToken(a, usdc, 0L, t0, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 0L, t0, setOf(a)))
    }

    @Test fun tokenCapCountsARollingWindowPerMint() {
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        // Setting the first cap for a mint is a loosening: PIN + 24 h cooldown.
        assertTrue(p.tokenLimitChangeLoosens(usdc, 1_000_000L))
        assertEquals(t0 + day, p.requestTokenLimit(usdc, 1_000_000L, t0))
        assertEquals(0L, p.dailyTokenLimitUnits(usdc)) // not yet effective
        assertTrue(p.checkToken(a, usdc, 1L, t0, emptySet()) is Verdict.Blocked)
        p.settle(t0 + day)
        assertEquals(1_000_000L, p.dailyTokenLimitUnits(usdc))
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 600_000L, t0 + day, emptySet()))
        p.recordTokenSpend(usdc, 600_000L, t0 + day)
        assertEquals(400_000L, p.tokenRemaining(usdc, t0 + day))
        assertEquals(
            Verdict.Blocked(SendPolicy.TOKEN_LIMIT_PREFIX + usdc + "|400000"),
            p.checkToken(a, usdc, 400_001L, t0 + day, emptySet()),
        )
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 400_000L, t0 + day, emptySet()))
        // Another mint is unaffected: still no cap, still blocked.
        assertTrue(p.checkToken(a, usdt, 1L, t0 + day, emptySet()) is Verdict.Blocked)
        // 24 h after the spend the window reopens.
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 1_000_000L, t0 + 2 * day, emptySet()))
    }

    @Test fun tokenCapLoweringAppliesNowAndRaisingWaits() {
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        p.requestTokenLimit(usdc, 1_000_000L, t0); p.settle(t0 + day)
        assertEquals(1_000_000L, p.dailyTokenLimitUnits(usdc))
        // Lowering is immediate.
        assertEquals(t0 + day, p.requestTokenLimit(usdc, 100_000L, t0 + day))
        assertEquals(100_000L, p.dailyTokenLimitUnits(usdc))
        assertFalse(p.tokenLimitChangeLoosens(usdc, 50_000L))
        // Raising waits a full day.
        assertTrue(p.tokenLimitChangeLoosens(usdc, 500_000L))
        assertEquals(t0 + 2 * day, p.requestTokenLimit(usdc, 500_000L, t0 + day))
        assertEquals(100_000L, p.dailyTokenLimitUnits(usdc))
        p.settle(t0 + 2 * day)
        assertEquals(500_000L, p.dailyTokenLimitUnits(usdc))
        // Removing the cap (0) tightens immediately: the token is blocked again.
        assertEquals(t0 + 2 * day, p.requestTokenLimit(usdc, 0L, t0 + 2 * day))
        assertEquals(0L, p.dailyTokenLimitUnits(usdc))
        assertTrue(p.checkToken(a, usdc, 1L, t0 + 2 * day, emptySet()) is Verdict.Blocked)
    }

    @Test fun unanchoredTokenSpendIsCountedAndAnchored() {
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        p.requestTokenLimit(usdc, 1_000_000L, t0); p.settle(t0 + day)
        p.recordUnanchoredTokenSpend(usdc, 700_000L)
        assertEquals(300_000L, p.tokenRemaining(usdc, t0 + day))
        assertTrue(p.needsTokenSettle())
        // Anchoring to the first verified network timestamp keeps the spend in the window from then on.
        p.settle(t0 + day + 5_000L)
        assertFalse(p.needsTokenSettle())
        assertEquals(300_000L, p.tokenRemaining(usdc, t0 + day + 5_000L))
        assertEquals(1_000_000L, p.tokenRemaining(usdc, t0 + 2 * day + 5_000L))
    }

    @Test fun corruptedTokenLogFailsClosedFor24h() {
        val store = Mem()
        val p = SendPolicy(store)
        p.requestLimit(5_000_000_000L, t0)
        p.requestTokenLimit(usdc, 1_000_000L, t0); p.settle(t0 + day)
        p.recordTokenSpend(usdc, 100_000L, t0 + day)
        store.m["sp.tspent"] = "{not json"
        assertEquals(SendPolicy.CORRUPT_SPEND, p.tokenSpentInWindow(usdc, t0 + day))
        assertEquals(0L, p.tokenRemaining(usdc, t0 + day))
        assertTrue(p.checkToken(a, usdc, 1L, t0 + day, emptySet()) is Verdict.Blocked)
        // The damage expires one window after it was recorded, like the SOL ledger.
        assertEquals(1_000_000L, p.tokenRemaining(usdc, t0 + 2 * day + 1))
        assertEquals(Verdict.Allowed, p.checkToken(a, usdc, 1_000_000L, t0 + 2 * day + 1, emptySet()))
    }

    @Test fun tokenSpendsDoNotConsumeTheSolLimitAndViceVersa() {
        val p = SendPolicy(Mem())
        p.requestLimit(5_000_000_000L, t0)
        p.requestTokenLimit(usdc, 1_000_000L, t0); p.settle(t0 + day)
        p.recordTokenSpend(usdc, 400_000L, t0 + day)
        assertEquals(5_000_000_000L, p.remaining(t0 + day)) // SOL allowance untouched by token sends
        p.recordSpend(5_000_000_000L, t0 + day)
        assertEquals(0L, p.remaining(t0 + day))
        assertEquals(600_000L, p.tokenRemaining(usdc, t0 + day)) // token allowance untouched by SOL sends
    }

    @Test fun futureRecordsCannotPinTheWindowShut() {
        val p = SendPolicy(Mem())
        p.requestLimit(1_000_000_000L, t0)
        p.recordSpend(1_000_000_000L, t0 + 30 * day)                        // garbage clock entry
        assertEquals(1_000_000_000L, p.remaining(t0))
    }

    @Test fun contactBookValidatesAndIsBounded() {
        val p = SendPolicy(Mem())
        p.addContact(a, "  Corretora  ", t0)
        assertEquals("Corretora", p.contact(a)!!.name)
        assertTrue(runCatching { p.addContact(a, "Outra", t0) }.isFailure)  // duplicate address
        assertTrue(runCatching { p.addContact(b, "   ", t0) }.isFailure)    // blank name
        p.renameContact(a, "Cofre")
        assertEquals("Cofre", p.contact(a)!!.name)
        assertEquals(t0, p.contact(a)!!.addedAtMs)                           // renaming never resets the 24 h clock
    }

    @Test fun corruptedStoreFailsToSafeDefaults() {
        val m = Mem(); m.m["sp.book"] = "{not json"; m.m["sp.pending"] = "[]"; m.m["sp.spent"] = "x"
        val p = SendPolicy(m)
        assertTrue(p.contacts().isEmpty()); assertNull(p.pending())
        // A damaged spend log fails closed: the window counts as full for 24 h, then the limit is available again.
        assertEquals(SendPolicy.CORRUPT_SPEND, p.spentInWindow(t0))
        p.requestLimit(5_000_000_000L, t0)
        assertTrue(p.check(a, 1, t0 + 1, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.check(a, 1, t0 + SendPolicy.WINDOW_MS + 1, emptySet()))
    }

    @Test fun damagedBookKeepsReadableEntriesAndRefusesMutations() {
        val m = Mem()
        m.m["sp.book"] = """[{"a":"$a","n":"Corretora","t":$t0,"k":"P"},{"n":"SemEndereco","t":$t0},"nao-e-objeto"]"""
        val p = SendPolicy(m)
        // One bad entry no longer discards the whole book: the readable contact survives.
        assertEquals(listOf("Corretora"), p.contacts().map { it.name })
        assertTrue(p.contactsDamaged)
        val rawBefore = m.m["sp.book"]
        // Any mutation that would rewrite the book is refused instead of silently deleting the
        // unreadable entries (the old behaviour: the next add saved only the new contact).
        assertTrue(runCatching { p.addContact(b, "Outro", t0) }.isFailure)
        assertTrue(runCatching { p.renameContact(a, "Cofre") }.isFailure)
        assertTrue(runCatching { p.removeContact(a) }.isFailure)
        assertEquals("nothing was overwritten", rawBefore, m.m["sp.book"])
        assertEquals("Corretora", p.contact(a)?.name)
        // The surviving contact is still usable (and still gated by its 24 h window).
        p.enableAllowlist()
        assertTrue(p.check(a, 1, t0 + day - 1, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.check(a, 1, t0 + day, emptySet()))
    }

    @Test fun fullyCorruptBookReadsEmptyAndRefusesAdd() {
        val m = Mem(); m.m["sp.book"] = "{not json"
        val p = SendPolicy(m)
        assertTrue(p.contacts().isEmpty())
        assertTrue(p.contactsDamaged)
        assertTrue(runCatching { p.addContact(a, "Corretora", t0) }.isFailure)
        assertEquals("{not json", m.m["sp.book"])
    }

    @Test fun discardDamagedEntriesKeepsGoodContactsAndUnblocksAdds() {
        val m = Mem()
        m.m["sp.book"] = """[{"a":"$a","n":"Corretora","t":$t0,"k":"P"},{"n":"SemEndereco","t":$t0}]"""
        val p = SendPolicy(m)
        assertTrue(p.contactsDamaged)
        p.discardDamagedEntries()
        assertFalse(p.contactsDamaged)
        assertEquals(listOf("Corretora"), p.contacts().map { it.name })
        p.addContact(b, "Outro", t0)
        assertEquals(listOf("Corretora", "Outro"), p.contacts().map { it.name }.sorted())
        // Repair is a no-op on an intact book.
        p.discardDamagedEntries()
        assertEquals(2, p.contacts().size)
    }

    @Test fun settleNeverOverwritesDamagedBook() {
        val m = Mem()
        m.m["sp.book"] = """[{"a":"$a","n":"Offline","t":${SendPolicy.UNANCHORED_CONTACT_TIME},"k":"P"},{"n":"SemEndereco","t":$t0}]"""
        val p = SendPolicy(m)
        p.settle(t0)
        assertTrue("damaged book is still flagged", p.contactsDamaged)
        assertEquals("readable entry kept, still unanchored (fail closed)", SendPolicy.UNANCHORED_CONTACT_TIME, p.contact(a)?.addedAtMs)
    }

    @Test fun r5UnanchoredConfirmedSpendPersistsWithoutDeviceClockAndReconcilesOnNetworkTime() {
        val store = Mem()
        val p1 = SendPolicy(store)
        p1.requestLimit(5_000_000_000L, t0)

        // Post-confirmation network clock failure: spend is recorded without consulting System.currentTimeMillis()
        // (so a device clock skewed +2h into the future or back to 1970 cannot make the spend disappear).
        p1.recordUnanchoredSpend(3_500_000_000L)
        assertEquals(3_500_000_000L, p1.unanchoredSpendLamports())
        assertEquals(1_500_000_000L, p1.remaining(t0))

        // Survives app restart on the same persistent store before network clock returns.
        val p2 = SendPolicy(store)
        assertEquals(1_500_000_000L, p2.remaining(t0))
        assertTrue(p2.check(b, 2_000_000_000L, t0 + 5_000L, emptySet()) is Verdict.Blocked)

        // check() settles & anchors the unanchored spend to the verified network timestamp (t0 + 5_000L).
        assertEquals(0L, p2.unanchoredSpendLamports())
        assertEquals(3_500_000_000L, p2.spentInWindow(t0 + 5_000L))
        assertEquals(Verdict.Allowed, p2.check(b, 1_500_000_000L, t0 + 5_000L, emptySet()))
        // Window reopens 24h after the anchored network timestamp.
        assertEquals(Verdict.Allowed, p2.check(b, 5_000_000_000L, t0 + 5_000L + SendPolicy.WINDOW_MS + 1L, emptySet()))
    }

    @Test fun m16RecordedSpendSignaturesAreIdempotentAndBounded() {
        val p = SendPolicy(Mem())
        val sig = "5KtV1GkZxX9QwErTyUiOpAsDfGhJkLzXcVbNm1234567890abcdefghij"
        assertFalse(p.isSpendRecorded(sig))
        p.markSpendRecorded(sig)
        assertTrue(p.isSpendRecorded(sig))
        assertEquals(setOf(sig), p.recordedSpendSignatures())
        p.markSpendRecorded(sig) // same signed bytes retried: still one entry, never a double debit
        assertEquals(1, p.recordedSpendSignatures().size)
        // Bounded to the most recent entries; the newest signature is always kept.
        repeat(SendPolicy.MAX_RECORDED_SPENDS + 10) { p.markSpendRecorded("sig$it") }
        val kept = p.recordedSpendSignatures()
        assertEquals(SendPolicy.MAX_RECORDED_SPENDS, kept.size)
        assertTrue(kept.contains("sig${SendPolicy.MAX_RECORDED_SPENDS + 9}"))
        assertFalse(kept.contains(sig)) // oldest fell out; recomposition may over-count it once (fails closed)
    }

    @Test fun m16DamagedRecordedSetFailsClosedAndHealsOnNextMark() {
        val m = Mem(); m.m["sp.recorded"] = "{not json"
        val p = SendPolicy(m)
        assertTrue(p.recordedSpendSignatures().isEmpty())
        assertFalse(p.isSpendRecorded("abc"))
        p.markSpendRecorded("abc")
        assertTrue(p.isSpendRecorded("abc"))
        assertEquals(setOf("abc"), p.recordedSpendSignatures())
    }

    @Test fun r5OfflineContactSentinelNeverBypassesAllowlistCooldownRegardlessOfDeviceClock() {
        val store = Mem()
        val p = SendPolicy(store)
        // Contact added while allowlist was off and dual-RPC network time was unreachable.
        p.addContact(a, "OfflineFriend", SendPolicy.UNANCHORED_CONTACT_TIME)
        p.enableAllowlist()

        // Even before reconciliation, c.addedAtMs > nowMs blocks immediately; check() reconciles to verified t0
        // and still enforces the full 24 h cooldown starting from t0!
        assertTrue(p.check(a, 1_000L, t0, emptySet()) is Verdict.Blocked)
        assertEquals(t0, p.contact(a)!!.addedAtMs)
        assertTrue(p.check(a, 1_000L, t0 + day - 1L, emptySet()) is Verdict.Blocked)
        assertEquals(Verdict.Allowed, p.check(a, 1_000L, t0 + day, emptySet()))
    }
}
