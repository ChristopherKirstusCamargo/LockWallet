package com.lockwallet.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T5 (remediação 5.13.0): M-31 — o quiz de confirmação da frase era burlável por tentativas
 * ilimitadas (1/64 por tentativa) — e L-53 — o nome do arquivo .lwrp exportado embutia o nome
 * da carteira. Ambos vivem em AppController.kt.
 */
class QuizGuardTest {
    private fun draft() = Draft(FlowMode.CREATE)

    @Test fun firstFailuresAreFreeThenLockoutEscalates() {
        val d = draft()
        val t0 = 100_000L
        d.recordQuizFailure(t0)
        d.recordQuizFailure(t0)
        assertFalse("two wrong answers do not lock yet", d.quizLocked(t0))
        assertEquals(2, d.quizFailures)
        // 3rd failure: 30 s lockout.
        d.recordQuizFailure(t0)
        assertTrue(d.quizLocked(t0))
        assertTrue(d.quizLocked(t0 + 29_999L))
        assertFalse(d.quizLocked(t0 + 30_000L))
        // 4th: 60 s; 5th: 5 min; 6th and beyond: 15 min cap.
        d.recordQuizFailure(t0 + 30_000L)
        assertFalse(d.quizLocked(t0 + 30_000L + 60_000L))
        d.recordQuizFailure(t0 + 90_000L)
        assertFalse(d.quizLocked(t0 + 90_000L + 300_000L))
        d.recordQuizFailure(t0 + 390_000L)
        assertTrue(d.quizLocked(t0 + 390_000L + 899_999L))
        assertFalse(d.quizLocked(t0 + 390_000L + 900_000L))
        d.recordQuizFailure(t0 + 1_290_000L)
        assertFalse("lockout caps at 15 min", d.quizLocked(t0 + 1_290_000L + 900_000L))
    }

    @Test fun resetClearsFailuresAndLockout() {
        val d = draft()
        repeat(3) { d.recordQuizFailure(100_000L) }
        assertTrue(d.quizLocked(100_000L))
        d.resetQuizFailures()
        assertEquals(0, d.quizFailures)
        assertFalse(d.quizLocked(100_000L))
    }

    @Test fun exportFileNameIsFixedAndContainsNoWalletName() {
        assertEquals("lock-wallet-backup.lwrp", lwrpExportFileName())
    }
}
