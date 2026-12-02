package com.lockwallet.custody.local

import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class SealConcurrencyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun racSealSerializesConcurrentSealCallsWithoutOrphans() {
        val kek = FakeKekStore()
        val p = LocalSecureProvider(tmp.root, kek, FakeClock())
        val pin = "839174".toCharArray()
        val m0 = PendingMaterial.generate(12)
        val first = m0.use { m ->
            p.seal(p.beginNewVault(AuthMode.PIN_ONLY), m, m.discover(1)[0], "Main", newPin = pin)
        }
        val ver1 = (p.completeUnlock(p.beginUnlock(first.id), pin) as UnlockResult.Success).session.use { it.pinVerification() }
        val ver2 = (p.completeUnlock(p.beginUnlock(first.id), pin) as UnlockResult.Success).session.use { it.pinVerification() }

        val m1 = PendingMaterial.generate(12)
        val m2 = PendingMaterial.generate(12)
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val f1 = pool.submit<WalletInfo> {
            ready.countDown(); go.await()
            m1.use { m -> p.seal(p.beginSealExisting(), m, m.discover(1)[0], "Second", verification = ver1) }
        }
        val f2 = pool.submit<WalletInfo> {
            ready.countDown(); go.await()
            m2.use { m -> p.seal(p.beginSealExisting(), m, m.discover(1)[0], "Third", verification = ver2) }
        }
        ready.await()
        go.countDown()
        f1.get()
        f2.get()
        pool.shutdown()

        assertEquals(3, p.wallets().size)
        assertEquals(3, File(tmp.root, "envelopes").listFiles()?.size ?: 0)
    }
}
