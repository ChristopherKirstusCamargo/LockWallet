package com.lockwallet.custody.local

import com.lockwallet.custody.local.storage.AtomicFiles
import com.lockwallet.custody.local.storage.WriteStep
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Crash : RuntimeException()

    @Test fun crashAtEveryStepLeavesOldOrNewNeverPartial() {
        for (step in WriteStep.entries) {
            val f = File(tmp.root, "x-$step")
            f.writeBytes(byteArrayOf(1, 2, 3))
            val r = runCatching { AtomicFiles { if (it == step) throw Crash() }.write(f, byteArrayOf(9, 9, 9, 9)) {} }
            assertTrue(r.exceptionOrNull() is Crash)
            val now = f.readBytes()
            if (step == WriteStep.RENAMED) assertArrayEquals(byteArrayOf(9, 9, 9, 9), now) else assertArrayEquals(byteArrayOf(1, 2, 3), now)
            AtomicFiles().cleanup(tmp.root)
            assertFalse(File(tmp.root, f.name + AtomicFiles.TMP_SUFFIX).exists())
        }
    }

    @Test fun validationFailureKeepsOld() {
        val f = File(tmp.root, "y")
        f.writeBytes(byteArrayOf(1))
        assertTrue(runCatching { AtomicFiles().write(f, byteArrayOf(2)) { error("bad") } }.isFailure)
        assertArrayEquals(byteArrayOf(1), f.readBytes())
    }

    @Test fun validationFailureDoesNotAbandonTheTempFile() {
        // M-10: a failed validation used to leave the temp file (a full copy of the target) on disk.
        val f = File(tmp.root, "z")
        f.writeBytes(byteArrayOf(1))
        assertTrue(runCatching { AtomicFiles().write(f, byteArrayOf(2, 2)) { error("bad") } }.isFailure)
        assertArrayEquals(byteArrayOf(1), f.readBytes())
        assertFalse(File(tmp.root, f.name + AtomicFiles.TMP_SUFFIX).exists())
    }

    @Test fun shredOverwritesVerifiesAndDeletes() {
        val f = File(tmp.root, "s")
        f.writeBytes(ByteArray(100) { 7 })
        assertTrue(AtomicFiles().shred(f))
        assertFalse(f.exists())
        assertTrue(AtomicFiles().shred(File(tmp.root, "missing")))
    }
}
