package com.lockwallet.app

import android.content.ClipDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** T7 / M-46: a shielded address copy must be marked sensitive (API 33+). */
@RunWith(AndroidJUnit4::class)
class SensitiveClipboardTest {
    @Test fun shieldedAddressClipIsMarkedSensitive() {
        val addr = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"
        val clip = sensitiveAddressClip(addr)
        assertEquals(addr, clip.getItemAt(0).text.toString())
        assertTrue("clip must be marked sensitive",
            clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }
}
