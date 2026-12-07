package com.lockwallet.app.security

import com.lockwallet.app.ui.validPastedAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M-47: the "Colar" chip in the Send address field must only ever display a valid Solana address.
 * Anything else on the clipboard — recovery phrase, private key, stray text — must be rejected
 * before it reaches the visible field. The clipboard wipe itself is covered by SecretPasteTest
 * (readAndClearClipboard); the chip now routes through that same pasteSecret path.
 */
class PasteAddressTest {

    // System Program (32 zero bytes) and two real-world 32-byte addresses.
    private val systemProgram = "11111111111111111111111111111111"
    private val voteProgram = "Vote111111111111111111111111111111111111111"
    private val someWallet = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"

    // 12-word BIP39 phrase; joined without spaces it is valid Base58 alphabet but 60 bytes, not 32.
    private val phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    // 64-byte base58 private key (88 chars): decodes fine as Base58, but is not a 32-byte address.
    private val privateKey = "4bsvFWi7DpfGAXb8Sz3C8zmSYuenQmzW91KE1biFMeLfRFPb22Zxwj1qPcWxk4WRQFEkhaxDigFpRLRh474GhP9s"

    @Test fun validAddressesPassThroughUnchanged() {
        assertEquals(systemProgram, validPastedAddress(systemProgram))
        assertEquals(voteProgram, validPastedAddress(voteProgram))
        assertEquals(someWallet, validPastedAddress(someWallet))
    }

    @Test fun surroundingWhitespaceIsStripped() {
        assertEquals(someWallet, validPastedAddress("  $someWallet\n"))
        assertEquals(someWallet, validPastedAddress(someWallet.chunked(11).joinToString(" ")))
    }

    @Test fun recoveryPhraseIsRejected() {
        assertNull(validPastedAddress(phrase))
        assertNull(validPastedAddress(phrase.replace(" ", "")))
        assertNull(validPastedAddress(phrase.replace(" ", "\n")))
    }

    @Test fun privateKeyIsRejected() {
        assertNull(validPastedAddress(privateKey))
    }

    @Test fun nonAddressTextIsRejected() {
        assertNull(validPastedAddress(null))
        assertNull(validPastedAddress(""))
        assertNull(validPastedAddress("   "))
        assertNull(validPastedAddress("hello world"))
        assertNull(validPastedAddress("solana:$someWallet"))
        assertNull(validPastedAddress("0OIl")) // characters outside the Base58 alphabet
        assertNull(validPastedAddress(someWallet.drop(2))) // 42 chars: at most 31 bytes, not an address
        assertNull(validPastedAddress(someWallet + "1")) // 45 chars
        assertNull(validPastedAddress("111111111111111111111111111111111")) // 33 zero bytes, not 32
        assertNull(validPastedAddress("4".repeat(400))) // long hostile input, not 32 bytes
    }
}
