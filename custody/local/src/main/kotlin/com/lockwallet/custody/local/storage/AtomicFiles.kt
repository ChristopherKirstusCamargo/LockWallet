package com.lockwallet.custody.local.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** Crash-injection points used by tests to prove the write protocol (ADR 0001 migration rules). */
enum class WriteStep { TEMP_WRITTEN, TEMP_SYNCED, READ_BACK_VALIDATED, RENAMED }

/**
 * temp → fsync → read-back → validate → atomic rename (→ best-effort dir fsync). The previous file is never
 * touched until the new content is fully validated; a crash at any step leaves either the old or the new file.
 */
class AtomicFiles(private val crashHook: (WriteStep) -> Unit = {}) {

    fun write(target: File, bytes: ByteArray, validate: (ByteArray) -> Unit) {
        val dir = target.absoluteFile.parentFile
        if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create dir")
        val tmp = File(dir, target.name + TMP_SUFFIX)
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            crashHook(WriteStep.TEMP_WRITTEN)
            out.flush()
            out.fd.sync()
        }
        crashHook(WriteStep.TEMP_SYNCED)
        val back = tmp.readBytes()
        if (!back.contentEquals(bytes)) { tmp.delete(); throw IOException("read-back mismatch") }
        // M-10: a failed validation or a failed rename used to abandon the temp file (a full copy of the
        // target) on disk. The crash hooks are not covered: a simulated crash must keep the temp file,
        // exactly like a real one — the next launch's cleanup() removes it.
        try {
            validate(back)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        crashHook(WriteStep.READ_BACK_VALIDATED)
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            tmp.delete(); throw IOException("atomic rename unsupported")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        // Persist the directory entry update where the filesystem supports directory fsync.
        // This is best-effort: some Android filesystems reject opening directories as FileChannels.
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        crashHook(WriteStep.RENAMED)
    }

    /**
     * Overwrites [file] with zeros, syncs, verifies the overwrite by reading back, deletes the file and
     * fsyncs the directory entry. Returns true only when the file is actually gone and the overwrite was
     * verified; false means the caller must not assume the bytes are gone (a later cleanup retries).
     * Flash wear-levelling can still keep old blocks (L-11) — this is a best-effort wipe of the live copy,
     * not a guarantee about freed flash pages.
     */
    fun shred(file: File): Boolean {
        if (!file.exists()) return true
        val overwritten = runCatching {
            val len = file.length()
            java.io.RandomAccessFile(file, "rws").use { r ->
                val chunk = ByteArray(8192)
                var remaining = len
                while (remaining > 0) {
                    val n = minOf(remaining, chunk.size.toLong()).toInt()
                    r.write(chunk, 0, n)
                    remaining -= n
                }
                r.fd.sync()
            }
            file.inputStream().buffered().use { inp ->
                val buf = ByteArray(8192)
                var n: Int
                while (inp.read(buf).also { n = it } >= 0) {
                    if (buf.take(n).any { it != 0.toByte() }) return@runCatching false
                }
            }
            true
        }.getOrDefault(false)
        if (!overwritten) return false
        if (!file.delete()) return false
        file.parentFile?.let { dir ->
            runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        }
        return !file.exists()
    }

    /** Leftover temp files from an interrupted write are ignored by readers and removed here. */
    fun cleanup(dir: File) {
        dir.listFiles()?.filter { it.name.endsWith(TMP_SUFFIX) }?.forEach { shred(it) }
    }

    companion object { const val TMP_SUFFIX = ".tmp" }
}
