package com.lockwallet.custody.local

import com.lockwallet.custody.local.keystore.AuthMode
import org.junit.Assert.assertEquals
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

/**
 * Shared helpers for the TST1 (vault/PIN/biometry/KEK) regression suite of the 5.13.0 remediation.
 * Everything here is test-only and reuses the patterns of UpgradeMigrationTest / BiometricUnlockTest.
 */

/** A restored genuine 5.10.0 PIN_ONLY installation (test fixture `r5/v5100-pinonly-1w`). */
internal data class Tst1Restored(val root: File, val pin: String, val ids: List<String>, val phrase: String)

internal object Tst1Support {
    /**
     * Restores the real 5.10.0 PIN_ONLY fixture into a fresh folder and plants its KEK in [kek].
     * It bypasses [LocalSecureProvider.beginNewVault] on purpose, so it keeps producing a legacy
     * PIN_ONLY vault even after the provider refuses to *create* new PIN_ONLY vaults (H-01 fix).
     */
    fun restorePinOnlyFixture(tmp: TemporaryFolder, kek: FakeKekStore, clock: FakeClock): Tst1Restored {
        val src = File(checkNotNull(Tst1Support::class.java.getResource("/r5/v5100-pinonly-1w")).toURI())
        val root = tmp.newFolder()
        src.copyRecursively(root, overwrite = true)
        val props = Properties().also { pr -> File(root, "manifest.properties").inputStream().use(pr::load) }
        File(root, "manifest.properties").delete()
        val alias = props.getProperty("aliasId").hex()
        val mode = checkNotNull(AuthMode.ofId(props.getProperty("authMode").toInt()))
        assertEquals("fixture must be a legacy PIN_ONLY vault", AuthMode.PIN_ONLY, mode)
        kek.put(alias, props.getProperty("kek").hex(), mode)
        kek.createAttemptMacKey(alias)
        val p = LocalSecureProvider(root, kek, clock)
        p.attempts.recordSuccess()
        return Tst1Restored(root, props.getProperty("pin"), props.getProperty("wallets").split(','), props.getProperty("phrase0"))
    }

    fun envFile(root: File, id: String) = File(root, "envelopes/$id.lwle")
    fun prevFile(root: File, id: String) = File(root, "envelopes/$id.lwle.prev")
    fun blockFile(root: File) = File(root, "envelopes/upgrade.blocked")
}
