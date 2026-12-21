package com.btbridge.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The phone's transfer folder for the USB cable (PROTOCOL.md section 10). The cable itself needs a real phone. */
class UsbStageTest {
    private val base: File = Files.createTempDirectory("btusb").toFile()
    private val stage = UsbStage({ base }, { "ready" })
    private val dir = File(base, UsbStage.DIR)
    private val data = ByteArray(700_000) { (it * 31).toByte() }

    @Test fun markStaysTheSame() {
        val m = stage.mark()
        assertTrue(File(dir, m).isFile)
        assertEquals(m, stage.mark())
        assertEquals("a second app start finds the same mark", m, UsbStage({ base }, { "ready" }).mark())
    }

    @Test fun putThenTake() {
        stage.mark()
        val name = stage.put(data.inputStream(), data.size.toLong(), null) { }
        assertArrayEquals(data, File(dir, name).readBytes())
        val target = File(base, "תיקייה/קובץ.bin")
        stage.take(name, data.size.toLong(), target, null) { }
        assertArrayEquals(data, target.readBytes())
        assertFalse(File(dir, name).exists())
    }

    @Test fun wrongSizeIsRefused() {
        stage.mark()
        assertTrue(runCatching { stage.put(data.inputStream(), data.size + 1L, null) { } }.isFailure)
        val name = stage.put(data.inputStream(), data.size.toLong(), null) { }
        val target = File(base, "חתוך.bin")
        assertTrue(runCatching { stage.take(name, data.size + 1L, target, null) { } }.isFailure)
        assertFalse(target.exists())
    }

    @Test fun namesNeverLeaveTheFolder() {
        stage.mark()
        val outside = File(base, "x.btusb").apply { writeText("a") }
        stage.remove("../x.btusb")
        assertTrue(outside.exists())
        assertTrue(runCatching { stage.take("../x.btusb", 1, File(base, "y"), null) { } }.isFailure)
    }

    @Test fun cleaningKeepsTheMarkAndWaitsWhileInUse() {
        val m = stage.mark()
        val name = stage.put(data.inputStream(), data.size.toLong(), null) { }
        stage.clean()
        assertTrue("in use", File(dir, name).exists())
        UsbStage({ base }, { "ready" }).clean()
        assertFalse(File(dir, name).exists())
        assertTrue(File(dir, m).exists())
    }
}
