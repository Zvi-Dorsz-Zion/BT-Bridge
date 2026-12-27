package com.btbridge.app.core

import java.io.IOException
import java.util.concurrent.ExecutionException

/**
 * Reads a file of the computer the way another app reads it: from any place, a little at a time. It is brought in pieces, small ones
 * where the app jumps around (the index at the end of a ZIP, for example) and bigger ones the longer it reads in order, with the next
 * piece on its way before it is needed. Only the last few pieces are held.
 *
 * [largest] is the size of the biggest piece now, [later] runs something in the background, and [fetch] brings a piece (it blocks).
 * [read] is called by one thread at a time.
 */
class RangeReader(private val size: Long, private val largest: () -> Int, private val later: (() -> Unit) -> Unit,
                  private val fetch: (Long, Int) -> ByteArray) {
    private class Piece(val at: Long, val len: Int) {
        val data = Promise<ByteArray>()
        val end: Long get() = at + len
        fun has(pos: Long) = pos >= at && pos < end
    }

    private val pieces = ArrayDeque<Piece>()

    /** How many bytes were put in [into]: less than [count] only at the end of the file. */
    fun read(offset: Long, count: Int, into: ByteArray): Int {
        val want = (size - offset).coerceIn(0L, count.toLong()).toInt()
        var done = 0
        var again = false
        while (done < want) {
            val pos = offset + done
            val p = pieces.firstOrNull { it.has(pos) } ?: ask(pos - pos % SMALL, SMALL)
            // By what this read takes from it, so that one who reads in big steps also gets bigger pieces.
            if (minOf(offset + want, p.end) - p.at >= p.len / 2 && p.end < size && pieces.none { it.has(p.end) })
                ask(p.end, minOf(p.len * 2L, maxOf(largest(), SMALL).toLong()).toInt())
            val data = try { p.data.get() } catch (e: Exception) {
                // The link may have changed in the middle. Once more, over the one that there is now.
                pieces.remove(p)
                if (again) throw if (e is ExecutionException) e.cause ?: e else e
                again = true
                continue
            }
            again = false
            val from = (pos - p.at).toInt()
            val n = minOf(want - done, data.size - from)
            if (n <= 0) throw IOException("הקובץ קצר ממה שציפינו")
            System.arraycopy(data, from, into, done, n)
            done += n
        }
        return done
    }

    private fun ask(at: Long, len: Int): Piece {
        val p = Piece(at, minOf(len.toLong(), size - at).toInt())
        while (pieces.size >= HELD) pieces.removeFirst()
        pieces.addLast(p)
        later { try { p.data.complete(fetch(p.at, p.len)) } catch (e: Throwable) { p.data.completeExceptionally(e) } }
        return p
    }

    companion object {
        const val SMALL = 64 * 1024
        private const val HELD = 3
    }
}
