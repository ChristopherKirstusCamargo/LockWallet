package com.lockwallet.custody.local

import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 5.XX confidential balance audit: every confidential call (sync, proof preparation) holds the session's
 * monitor for its whole network round trip. Closing the session (lock, background, leaving the screen) runs on
 * the main thread and must never wait for that call; the native layer discards the in-flight result itself.
 */
class ConfidentialSessionCloseTest {
    @get:Rule val tmp = TemporaryFolder()
    private val kek = FakeKekStore()
    private val clock = FakeClock()
    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")
    private val spec = Fixtures.json("lockwallet-spec-23-1.json")["mnemonic"].asString

    private fun session(): UnlockedWallet {
        val p = LocalSecureProvider(tmp.root, kek, clock)
        val w = PendingMaterial.fromPhrase(spec.toCharArray()).use { m ->
            val t = p.beginNewVault(AuthMode.PIN_ONLY)
            p.seal(t, m, m.discover(1)[0], "Principal", newPin = pin.toCharArray())
        }
        val t = p.beginUnlock(w.id)
        return (p.completeUnlock(t, pin.toCharArray()) as UnlockResult.Success).session
    }

    @Test fun closeDoesNotWaitForAnInFlightConfidentialCall() {
        val s = session()
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Stands in for a privacyScanSol()/privacyPrepare*() call that is still waiting on the network.
        val inFlight = Thread { synchronized(s) { holding.countDown(); release.await(15, TimeUnit.SECONDS) } }
        inFlight.start()
        assertTrue(holding.await(5, TimeUnit.SECONDS))
        val closer = Thread { s.close() }
        closer.start()
        closer.join(2_000)
        val closedPromptly = !closer.isAlive
        release.countDown()
        inFlight.join(5_000)
        closer.join(5_000)
        assertTrue("close() must not block behind an in-flight confidential call", closedPromptly)
    }

    @Test fun aClosedSessionNeverReopensTheConfidentialKeys() {
        val s = session()
        s.close()
        val e = runCatching { s.privacyShieldedAddress() }.exceptionOrNull()
        // Refused before any key derivation or native call.
        assertEquals(CustodyException.Reason.AUTH_REQUIRED, (e as? CustodyException)?.reason)
        assertEquals(0, runCatching { s.close() }.exceptionOrNull()?.let { 1 } ?: 0)
    }
}
