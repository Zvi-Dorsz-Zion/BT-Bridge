package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of transfers that is kept when the app closes. */
class TransferLogTest {
    private fun done(name: String) = Transfer(name, upload = false, "FP").apply { active = false; succeeded = true; status = "הושלם ✓"; resultPath = "/x/$name" }

    @Test
    fun everythingComesBack() {
        val going = Transfer("סרט.mp4", upload = false, "FP") { _, _ -> }.apply {
            job = TransferJob("C:\\סרט.mp4", "/x/סרט.mp4", 5_000_000_000, 77).apply { move = true }
            total = 5_000_000_000; setDone(3_000_000_000); attempts = 2; at = 123
        }
        val (a, b) = TransferLog.read(TransferLog.write(listOf(going, done("א.txt"))))
        assertTrue(a.unfinished && a.started && !a.succeeded && !a.upload)
        assertEquals(listOf("סרט.mp4", "FP", 5_000_000_000, 3_000_000_000, 123L), listOf(a.name, a.peerFp, a.total, a.done, a.at))
        assertNull(a.resultPath)
        val j = a.job!!
        assertEquals(listOf<Any>("C:\\סרט.mp4", "/x/סרט.mp4", 5_000_000_000, 77L, false, true), listOf<Any>(j.remote, j.local, j.size, j.mtime, j.inbox, j.move))
        assertFalse(b.unfinished)
        assertEquals(listOf("הושלם ✓", "/x/א.txt"), listOf(b.status, b.resultPath))
        assertNull(b.job)
    }

    @Test
    fun aFileThatTheComputersBrowserDownloads() {
        // Still on its way to the computer: it runs, but not in the queue, and how fast is what the computer says.
        val coming = Transfer("א.zip", upload = false, "FP") { _, _ -> }.apply { pc = "guid-1"; status = "יורד למחשב"; total = 90; setDone(30); speed = 7 }
        assertTrue(coming.onComputer && coming.running && !coming.canResume)
        Thread.sleep(950)
        coming.tick()
        assertEquals(7L, coming.speed)
        // On the computer, and waits for an answer.
        val waits = Transfer("ב.zip", upload = false, "FP") { _, _ -> }.apply { pc = "guid-2"; job = TransferJob("C:\\ב.zip", "/x/ב.zip", 5, 7); active = false; asks = true }
        assertTrue(!waits.onComputer && waits.canResume)
        val (a, b) = TransferLog.read(TransferLog.write(listOf(coming, waits)))
        assertEquals(listOf<Any?>("guid-1", false, true, null), listOf<Any?>(a.pc, a.asks, a.unfinished, a.job))
        assertEquals(listOf<Any?>("guid-2", true, false, "C:\\ב.zip"), listOf<Any?>(b.pc, b.asks, b.unfinished, b.job?.remote))
        waits.restart()
        assertTrue(!waits.asks && waits.active)
    }

    @Test
    fun aFileThatTakesThePlaceOfAnother() {
        val t = Transfer("א", upload = true, "FP") { _, _ -> }.apply { job = TransferJob("C:\\א", "/x/א", 5, 7, overwrite = true) }
        val j = TransferLog.read(TransferLog.write(listOf(t))).single().job!!
        assertTrue(j.overwrite && !j.inbox)
    }

    @Test
    fun aTransferThatStillLooksForAFastLinkHasStarted() {
        val t = Transfer("א", upload = false).apply { status = "מעביר…" }
        val waiting = Transfer("ב", upload = false)
        assertEquals(listOf(true, false), TransferLog.read(TransferLog.write(listOf(t, waiting))).map { it.started })
    }

    @Test
    fun onlyTheNewestFinishedOnesAreKept() {
        // One that was interrupted long ago isn't pushed out by those that finished after it.
        val old = Transfer("ישן", upload = false).apply { active = false; interrupted = true }
        val back = TransferLog.read(TransferLog.write((1..300).map { done("$it") } + old))
        assertEquals(201, back.size)
        assertEquals(listOf("1", "200", "ישן"), listOf(back[0].name, back[199].name, back[200].name))
    }

    @Test
    fun aNameThatIsTakenByAnInterruptedDownload() {
        val f = java.io.File("/אין/תיקייה/תמונה.jpg")
        assertEquals("תמונה (1).jpg", FileService.uniqueFile(f) { it == f }.name)
    }
}
