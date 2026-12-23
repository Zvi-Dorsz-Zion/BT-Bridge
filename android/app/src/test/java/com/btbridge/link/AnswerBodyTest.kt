package com.btbridge.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The body of an answer between the bridge and an app: whole, empty, broken in the middle, and cut. */
class AnswerBodyTest {
    private fun sent(vararg pieces: ByteArray, end: Boolean = true, why: String? = null) = ByteArrayOutputStream().also { o ->
        pieces.forEach { AnswerBody.write(o, it) }
        if (end) AnswerBody.end(o, why)
    }.toByteArray()

    @Test fun whole() {
        val a = ByteArray(100_000) { it.toByte() }
        val b = byteArrayOf(-1, 0, 7)
        assertArrayEquals(a + b, AnswerBody(ByteArrayInputStream(sent(a, ByteArray(0), b))).readBytes())
        val one = AnswerBody(ByteArrayInputStream(sent(b)))
        assertEquals(listOf(255, 0, 7, -1, -1), List(5) { one.read() })
    }

    @Test fun empty() = assertEquals(0, AnswerBody(ByteArrayInputStream(sent())).readBytes().size)

    @Test fun brokenTellsWhy() {
        val e = assertThrows(IOException::class.java) { AnswerBody(ByteArrayInputStream(sent(ByteArray(10), why = "החיבור נותק"))).readBytes() }
        assertEquals("החיבור נותק", e.message)
    }

    @Test fun cutIsNotAnEnd() {
        val all = sent(ByteArray(10))
        for (n in listOf(0, 2, 9, 14, 16)) assertThrows(IOException::class.java) { AnswerBody(ByteArrayInputStream(all.copyOf(n))).readBytes() }
    }
}
