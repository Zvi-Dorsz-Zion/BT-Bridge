package com.btbridge.app.core

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom

/**
 * The phone's side of moving a file over the USB cable (PROTOCOL.md section 10). The computer reads and writes the phone's
 * storage by itself, the way File Explorer does, so all that happens here is a folder that both sides know: files the
 * computer should take are put in it, and files it brought are moved from it to where they belong.
 */
class UsbStage(
    /** The top of the phone's storage: the computer finds the folder there without going through others. */
    private val base: () -> File,
    /** "ready" (a computer can read files over the cable), "locked" (a cable, but not set to "file transfer") or "off". */
    val state: () -> String,
    /** Files that were added to the folder or deleted from it. Old Android versions show the computer only what was reported. */
    private val changed: (List<File>) -> Unit = {},
) {
    private val dir: File get() = File(base(), DIR)
    @Volatile private var lastUse = 0L

    /** Something is going on: the folder isn't cleaned now. */
    fun touch() { lastUse = System.currentTimeMillis() }

    /**
     * Makes sure the folder is there, and returns the name of the empty file that marks it. The name is random, so the
     * computer can tell this phone from another one that is plugged in too.
     */
    @Synchronized
    fun mark(): String {
        touch()
        val d = dir
        if (!d.isDirectory && !d.mkdirs()) throw IOException("לא הצלחתי ליצור את התיקייה להעברה בכבל")
        // Keeps what passes here out of the gallery.
        File(d, NOMEDIA).createNewFile()
        val old = (d.list() ?: throw IOException("אין גישה לתיקייה להעברה בכבל")).filter { it.startsWith(MARK) }
        old.singleOrNull()?.let { return it }
        old.forEach { File(d, it).delete() }
        val f = File(d, MARK + random())
        if (!f.createNewFile()) throw IOException("לא הצלחתי לכתוב לתיקייה להעברה בכבל")
        changed(listOf(d, f))
        return f.name
    }

    /**
     * Copies a file into the folder for the computer to take, and returns its name there. It shows up under that name only
     * when it is whole. [progress] gets the bytes so far, about twice a second.
     */
    fun put(input: InputStream, size: Long, cancel: CancelToken?, progress: (Long) -> Unit): String {
        touch()
        val prep = File(dir, PREP)
        if (!prep.isDirectory && !prep.mkdirs()) throw IOException("לא הצלחתי ליצור את התיקייה להעברה בכבל")
        if (prep.usableSpace < size + SPARE) throw IOException("אין בטלפון מספיק מקום פנוי להעברה בכבל")
        val name = random() + EXT
        val tmp = File(prep, name)
        val out = File(dir, name)
        try {
            if (copy(input, tmp, cancel, progress) != size) throw IOException("הקובץ השתנה בזמן ההעברה")
            if (!tmp.renameTo(out)) throw IOException("לא הצלחתי להכין את הקובץ להעברה בכבל")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        changed(listOf(out))
        return name
    }

    /** Moves a file that the computer put in the folder to [target], after checking that all of it arrived. */
    fun take(name: String, size: Long, target: File, cancel: CancelToken?, progress: (Long) -> Unit) {
        touch()
        val f = file(name)
        // The last part may take a moment to show, since another process wrote it.
        for (i in 0 until 15) { if (f.length() == size) break; Thread.sleep(200) }
        if (f.length() != size) throw IOException("הקובץ הגיע חתוך דרך הכבל")
        target.parentFile?.mkdirs()
        if (!f.renameTo(target)) {
            // Another storage (a memory card): copied, and only a whole copy gets the name.
            val part = File(target.path + EXT)
            try {
                if (f.inputStream().use { copy(it, part, cancel, progress) } != size) throw IOException("שמירת הקובץ נכשלה")
                target.delete()
                if (!part.renameTo(target)) throw IOException("שמירת הקובץ נכשלה")
            } finally {
                part.delete()
            }
            f.delete()
        }
        changed(listOf(f))
    }

    fun remove(name: String) {
        val f = runCatching { file(name) }.getOrNull() ?: return
        if (f.delete()) changed(listOf(f))
    }

    /** Leftovers of transfers that were cut off. Nothing is deleted while the folder is in use. */
    fun clean() {
        if (System.currentTimeMillis() - lastUse < 30 * 60_000) return
        val left = dir.listFiles()?.filter { !it.name.startsWith(MARK) && it.name != NOMEDIA } ?: return
        left.forEach { it.deleteRecursively() }
        if (left.isNotEmpty()) changed(left)
    }

    /** Only a name that one of the two sides made, never a path out of the folder. */
    private fun file(name: String): File {
        if (!name.endsWith(EXT) || !name.removeSuffix(EXT).let { n -> n.isNotEmpty() && n.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' } })
            throw IOException("שם קובץ לא תקין")
        return File(dir, name)
    }

    private fun copy(input: InputStream, to: File, cancel: CancelToken?, progress: (Long) -> Unit): Long {
        var sum = 0L
        var told = System.currentTimeMillis()
        FileOutputStream(to).use { out ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                cancel?.throwIfCancelled()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                sum += n
                val now = System.currentTimeMillis()
                if (now - told >= 500) { told = now; touch(); progress(sum) }
            }
        }
        return sum
    }

    private fun random(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    companion object {
        /** The user sees this folder in the phone's file manager. */
        const val DIR = "גשר בלוטוס - העברה בכבל"
        const val MARK = "mark-"
        const val EXT = ".btusb"
        private const val PREP = ".prep"
        private const val NOMEDIA = ".nomedia"
        private const val SPARE = 64L * 1024 * 1024
    }
}

/** Decides whether a file goes over the cable (PROTOCOL.md section 10). */
object Usb {
    /** Set when the app starts; null in tests, and then everything goes the usual way. */
    @Volatile var stage: UsbStage? = null
    /** A short message for the user: how to turn the cable on. */
    @Volatile var hint: (String) -> Unit = {}
    /** The cable failed in the middle and a big file goes on without it: a chance to look for a fast link first. Blocking. */
    @Volatile var beforeFallback: (Session) -> Unit = {}
    @Volatile private var lastHint = 0L

    private const val BIG = 5L * 1024 * 1024

    /**
     * True when this computer sees this phone on a cable, and the file is big enough to be worth it: the few steps that every
     * file costs there take longer than sending a small one, and a lot less is worth it against Bluetooth than against Wi-Fi.
     * The answer is remembered for a minute. Blocking; never throws.
     */
    fun usable(s: Session, size: Long): Boolean {
        val st = stage ?: return false
        if (!s.has("usb") || s.peerOs != "windows" || size < (if (s.hasWifi) 4L * 1024 * 1024 else 64L * 1024)) return false
        when (st.state()) {
            "ready" -> Unit
            "locked" -> { if (size > BIG) tellHow(); return false }
            else -> return false
        }
        synchronized(s.usbLock) {
            val now = System.currentTimeMillis()
            if (now < s.usbUntil) return true
            if (now < s.usbRetryAt) return false
            val found = try {
                s.request(JSONObject().put("op", "usb").put("dir", UsbStage.DIR).put("mark", st.mark()), timeoutSec = 30).bool("found") == true
            } catch (e: Exception) {
                Log.w("usb: ${e.message}")
                false
            }
            if (found) s.usbUntil = System.currentTimeMillis() + 60_000 else s.usbRetryAt = System.currentTimeMillis() + 60_000
            return found
        }
    }

    private fun tellHow() {
        val now = System.currentTimeMillis()
        if (now - lastHint < 10 * 60_000) return
        lastHint = now
        hint("הטלפון מחובר בכבל. כדי להעביר קבצים דרך הכבל, הקש על ההתראה של אנדרואיד על החיבור ובחר \"העברת קבצים\".")
    }

    /** It didn't work: the next minute goes without the cable. */
    fun failed(s: Session, size: Long, e: Exception) {
        Log.w("usb transfer: $e, going on without the cable")
        synchronized(s.usbLock) {
            s.usbUntil = 0
            s.usbRetryAt = System.currentTimeMillis() + 60_000
        }
        if (size > BIG) beforeFallback(s)
    }
}

/** The end of a stream whose contents went over the cable: only the name of the file in the transfer folder. */
class UsbSink(private val whenReady: (String) -> Unit, private val whenFail: (String) -> Unit) : StreamSink {
    override fun onData(buf: ByteArray, off: Int, len: Int): Unit = throw ProtocolException("מידע לא צפוי בהעברה בכבל")
    override fun onEnd(end: JSONObject) {
        val name = end.str("usb")
        if (name.isNullOrEmpty()) whenFail("ההעברה בכבל נכשלה") else whenReady(name)
    }
    override fun onFail(why: String) = whenFail(why)
}
