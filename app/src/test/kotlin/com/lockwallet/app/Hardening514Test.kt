package com.lockwallet.app

import com.lockwallet.data.rpc.FeePreference
import com.lockwallet.data.rpc.FeeTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** LockWallet 5.XIV hardening: pure checks for LW2-05, LW-11, LW-31. */
@RunWith(RobolectricTestRunner::class)
class Hardening514Test {
    @Test fun absentFeePreferenceIsTheDefault() {
        val p = decodeFeePreference(null, 0L)
        assertEquals(FeeTier.STANDARD, p.tier)
        assertNull(p.maxTotalLamports)
    }

    @Test fun validFeePreferenceRoundTrips() {
        for (tier in FeeTier.entries) for (cap in listOf(0L, FeePreference.MIN_TOTAL_LAMPORTS, 20_000L, FeePreference.MAX_TOTAL_LAMPORTS)) {
            val p = decodeFeePreference(tier.name, cap)
            assertEquals(tier, p.tier)
            assertEquals(if (cap == 0L) null else cap, p.maxTotalLamports)
        }
    }

    @Test fun damagedTierNeverSpendsMore() {
        for (bad in listOf("", "FASTEST", "fast", "\u0000damaged", "STANDARD ")) {
            assertEquals(FeeTier.MINIMUM, decodeFeePreference(bad, 0L).tier)
        }
    }

    @Test fun damagedCeilingNeverOpens() {
        for (bad in listOf(-1L, 1L, FeePreference.MIN_TOTAL_LAMPORTS - 1, FeePreference.MAX_TOTAL_LAMPORTS + 1, Long.MAX_VALUE, Long.MIN_VALUE)) {
            assertEquals(FeePreference.MIN_TOTAL_LAMPORTS, decodeFeePreference("FAST", bad).maxTotalLamports)
        }
    }

    @Test fun phraseAndSecretScreensRefuseObscuredTouches() {
        val screens = listOf(Screen.ShowPhrase, Screen.Quiz, Screen.PinCreate, Screen.Send(), Screen.StakeNew, Screen.Contacts,
            Screen.RestoreInput(RestoreKind.LWRP), Screen.Reveal("00"), Screen.Export("00"))
        for (s in screens) assertTrue("$s must be sensitive", sensitiveScreen(s))
        assertTrue(phraseOrSecretScreen(Screen.ShowPhrase))
        assertTrue(phraseOrSecretScreen(Screen.RestoreInput(RestoreKind.LWRP)))
        assertFalse(phraseOrSecretScreen(Screen.Home))
        assertFalse(sensitiveScreen(Screen.Home))
    }

    @Test fun backupFileNameIsNeutral() {
        val name = AppController.backupFileName(java.time.LocalDate.of(2026, 12, 11))
        assertEquals("lock-wallet-backup-2026-12-11.lwrp", name)
    }

    @Test fun systemImageCheckRequiresSystemFlag() {
        assertFalse(systemImageApp(null))
        val app = android.content.pm.ApplicationInfo()
        assertFalse(systemImageApp(app))
        app.flags = android.content.pm.ApplicationInfo.FLAG_SYSTEM
        assertTrue(systemImageApp(app))
        app.flags = android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        assertTrue(systemImageApp(app))
    }
}
