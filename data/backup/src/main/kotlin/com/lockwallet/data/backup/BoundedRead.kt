package com.lockwallet.data.backup

import java.io.InputStream

object BoundedRead {
    /**
     * Reads at most [max] bytes; one extra byte proves the body is too large without reading it all.
     * A declared Content-Length above [max] should be refused by the adapter before calling this.
     */
    fun read(input: InputStream, max: Int = EncryptedBackupBlob.MAX_SIZE): ByteArray {
        require(max in 1..(1 shl 20))
        val buf = ByteArray(max + 1)
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        if (n > max) throw CloudBackupException(CloudBackupError.TOO_LARGE)
        return buf.copyOf(n)
    }
}
