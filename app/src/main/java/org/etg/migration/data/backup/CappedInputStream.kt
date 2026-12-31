package org.etg.migration.data.backup

import java.io.FilterInputStream
import java.io.InputStream

class CappedInputStream(source: InputStream, private var left: Long) : FilterInputStream(source) {
    override fun read(): Int {
        if (left <= 0L) return -1
        return super.read().also { if (it >= 0) left-- }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (left <= 0L) return -1
        return super.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
    }

    override fun skip(n: Long): Long = super.skip(minOf(n, left)).also { left -= it }

    override fun available(): Int = minOf(super.available().toLong(), left).toInt()

    override fun markSupported(): Boolean = false
}
