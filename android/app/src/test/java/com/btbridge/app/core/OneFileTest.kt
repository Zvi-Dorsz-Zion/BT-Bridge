package com.btbridge.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class OneFileTest {
    private val bytes = ByteArray(200_000) { (it * 7).toByte() }
    private fun file() = File.createTempFile("תוסף", ".otzplugin").apply { writeBytes(bytes); deleteOnExit() }
    private fun ask(url: String, how: String = "GET") = (URL(url).openConnection() as HttpURLConnection).apply { requestMethod = how; connectTimeout = 3000; readTimeout = 3000 }

    @Test fun givesOnlyThisFile() {
        OneFile(file()).start().use { f ->
            assertTrue(f.url, f.url.startsWith("http://127.0.0.1:") && f.url.endsWith(".otzplugin"))
            // More than once: the other app may try again.
            repeat(2) { assertArrayEquals(bytes, ask(f.url).inputStream.use { it.readBytes() }) }
            assertEquals(bytes.size, ask(f.url, "HEAD").contentLength)
            assertEquals(404, ask(f.url.substringBeforeLast('/') + "/other.otzplugin").responseCode)
            assertEquals(404, ask(f.url, "DELETE").responseCode)
        }
    }

    @Test fun endsByItself() {
        val f = OneFile(file(), millis = 200).start()
        Thread.sleep(700)
        assertTrue(runCatching { ask(f.url).responseCode }.isFailure)
    }

    @Test fun namesForAnAddress() {
        assertEquals("file.otzplugin", OneFile.plainName("תוסף חדש.otzplugin"))
        assertEquals("my-plugin12.otzplugin", OneFile.plainName("my-plugin 1.2.otzplugin"))
        assertEquals("abc", OneFile.plainName("a/b c"))
    }
}
