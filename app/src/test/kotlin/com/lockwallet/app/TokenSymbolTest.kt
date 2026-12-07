package com.lockwallet.app

import com.lockwallet.app.ui.S
import com.lockwallet.custody.local.material.MaterialError
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * T5 (remediação 5.13.0): M-27 — um token malicioso com símbolo "SOL"/"USDC"/"USDT" vazava nas
 * linhas de detalhe da revisão — e L-73 — o erro de restore revelava a posição da palavra
 * BIP-39 inválida.
 */
@RunWith(RobolectricTestRunner::class)
class TokenSymbolTest {
    @Test fun spoofedWellKnownSymbolsRenderAsToken() {
        assertEquals("Token", safeTokenDisplayName("SOL"))
        assertEquals("Token", safeTokenDisplayName("USDC"))
        assertEquals("Token", safeTokenDisplayName("USDT"))
        assertEquals("Token", safeTokenDisplayName("sol"))
        assertEquals("Token", safeTokenDisplayName("Usdt"))
    }

    @Test fun legitimateShortSymbolsPassThrough() {
        assertEquals("BONK", safeTokenDisplayName("BONK"))
        assertEquals("WIF", safeTokenDisplayName("WIF"))
        assertEquals("JUP", safeTokenDisplayName("JUP"))
        assertEquals("Solana", safeTokenDisplayName("Solana"))
    }

    @Test fun suspiciousShapesRenderAsToken() {
        assertEquals("Token", safeTokenDisplayName("My Token")) // spaces: issuer free text, not a symbol
        assertEquals("SOLANA2", safeTokenDisplayName("SOLANA2")) // short alnum, not a well-known code: shown as-is
        assertEquals("Token", safeTokenDisplayName("A".repeat(13))) // too long
        assertEquals("Token", safeTokenDisplayName("")) // empty
        assertEquals("Token", safeTokenDisplayName("SOL!")) // punctuation outside the allowed set
    }

    @Test fun restoreErrorNeverRevealsWordPosition() {
        // L-73: the message must not depend on which word was wrong — otherwise each attempt tells
        // the guesser which position to fix.
        assertEquals(
            S.material(MaterialError.UNKNOWN_WORD, 4),
            S.material(MaterialError.UNKNOWN_WORD, 9),
        )
        assertEquals(
            S.material(MaterialError.UNKNOWN_WORD, null),
            S.material(MaterialError.UNKNOWN_WORD, 0),
        )
    }
}
