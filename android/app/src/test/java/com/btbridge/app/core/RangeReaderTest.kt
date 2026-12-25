package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** A file of the computer that another app reads piece by piece. */
class RangeReaderTest {
    private val file = ByteArray(3_000_001) { ((it * 31 + it / 251) and 0xff).toByte() }
    private val asked = mutableListOf<Pair<Long, Int>>()

    private fun reader(size: Int = file.size, largest: Int = 512 * 1024, broken: (Int) -> Boolean = { false }) =
        RangeReader(size.toLong(), { largest }, { it() }) { at, len ->
            asked += at to len
            if (broken(asked.size)) throw IOException("החיבור נותק")
            file.copyOfRange(at.toInt(), at.toInt() + len)
        }

    @Test
    fun inOrder() {
        val r = reader()
        val buf = ByteArray(128 * 1024)
        var at = 0
        while (true) {
            val n = r.read(at.toLong(), buf.size, buf)
            if (n == 0) break
            assertTrue("at $at", buf.copyOf(n).contentEquals(file.copyOfRange(at, at + n)))
            at += n
        }
        assertEquals(file.size, at)
        // Nothing was brought twice, and the pieces grew up to the limit.
        assertEquals(file.size, asked.sumOf { it.second })
        assertEquals(RangeReader.SMALL, asked.first().second)
        assertEquals(512 * 1024, asked.maxOf { it.second })
    }

    @Test
    fun fromTheEndAndBack() {
        val r = reader()
        val buf = ByteArray(1000)
        for (at in listOf(file.size - 22, file.size - 5000, 10, 2_000_000, 65_530, 0)) {
            val n = r.read(at.toLong(), buf.size, buf)
            assertEquals(minOf(1000, file.size - at), n)
            assertTrue("at $at", buf.copyOf(n).contentEquals(file.copyOfRange(at, at + n)))
        }
        assertEquals(0, r.read(file.size.toLong(), 1000, buf))
        assertEquals(0, r.read(Long.MAX_VALUE, 1000, buf))
    }

    @Test
    fun anEmptyFile() = assertEquals(0, reader(size = 0).read(0, 10, ByteArray(10)))

    @Test
    fun aDroppedLinkIsTriedOnce() {
        val buf = ByteArray(1000)
        assertEquals(1000, reader(broken = { it == 1 }).read(0, 1000, buf))
        assertTrue(buf.contentEquals(file.copyOf(1000)))
        asked.clear()
        assertTrue(runCatching { reader(broken = { true }).read(0, 1000, buf) }.exceptionOrNull() is IOException)
        assertEquals(2, asked.size)
    }
}
