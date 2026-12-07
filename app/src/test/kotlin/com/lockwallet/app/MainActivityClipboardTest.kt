package com.lockwallet.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for M-42: the 120 s clipboard clear must survive process death.
 *
 * The first activity schedules the clear (persisting a wall-clock deadline); the
 * test then destroys it — simulating process death, which drops all in-memory
 * state — and starts a fresh activity, whose onResume flush must clear the
 * clipboard once the persisted deadline has passed.
 */
@RunWith(RobolectricTestRunner::class)
class MainActivityClipboardTest {
    @Test fun clipboardClearSurvivesProcessDeathViaPersistedDeadline() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val cm = app.getSystemService(ClipboardManager::class.java)!!
        MainActivity.rpcOverride = { null }

        val addr = "DNitFLkg3ovH8E8aGJaZnkk6eKhNyE8kodJPsb7mk3fE"
        cm.setPrimaryClip(ClipData.newPlainText("Endereço Solana", addr))

        val first = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
        val firstActivity = first.create().start().resume().get()
        try {
            firstActivity.scheduleClipboardClear(app, addr)

            // The schedule must be persisted (address + a future wall-clock deadline).
            val prefs = app.getSharedPreferences("clipboard-clear", Context.MODE_PRIVATE)
            assertEquals(addr, prefs.getString("addr", null))
            assertTrue(prefs.getLong("deadlineWallMs", 0L) > System.currentTimeMillis())

            // Move the persisted deadline into the past, then kill the process:
            // the fresh activity instance starts with empty in-memory state.
            prefs.edit().putLong("deadlineWallMs", System.currentTimeMillis() - 1_000L).apply()
        } finally {
            runCatching { first.pause().stop().destroy() }
        }

        val second = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
        try {
            second.create().start().resume()
            // onResume flushes the expired persisted clear.
            assertNull(cm.primaryClip)
            assertNull(app.getSharedPreferences("clipboard-clear", Context.MODE_PRIVATE).getString("addr", null))
        } finally {
            runCatching { second.pause().stop().destroy() }
        }
    }

    @Test fun clipboardClearDoesNotWipeUnrelatedContent() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val cm = app.getSystemService(ClipboardManager::class.java)!!
        MainActivity.rpcOverride = { null }

        val addr = "DNitFLkg3ovH8E8aGJaZnkk6eKhNyE8kodJPsb7mk3fE"
        cm.setPrimaryClip(ClipData.newPlainText("Endereço Solana", addr))

        val first = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
        val firstActivity = first.create().start().resume().get()
        try {
            firstActivity.scheduleClipboardClear(app, addr)
            // The user copies something else before the deadline: the clear must not
            // wipe the new content, only the address it was scheduled for.
            cm.setPrimaryClip(ClipData.newPlainText("other", "user text"))
            app.getSharedPreferences("clipboard-clear", Context.MODE_PRIVATE).edit()
                .putLong("deadlineWallMs", System.currentTimeMillis() - 1_000L).apply()
        } finally {
            runCatching { first.pause().stop().destroy() }
        }

        val second = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
        try {
            second.create().start().resume()
            assertEquals("user text", cm.primaryClip?.getItemAt(0)?.text?.toString())
        } finally {
            runCatching { second.pause().stop().destroy() }
        }
    }
}
