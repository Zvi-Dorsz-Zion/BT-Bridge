package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class RemoteItem(val name: String, val path: String, val isDir: Boolean, val size: Long, val mtime: Long) {
    /** The folder that holds it (shown next to search results). */
    val folder: String get() = if (path.length > name.length) path.dropLast(name.length).trimEnd('\\', '/') else ""
}

/** Search results; [more] is true when the other side stopped early (too many results, or too long). */
class SearchResult(val items: List<RemoteItem>, val more: Boolean)

/** What [RemoteFs.readPart] brings. */
class FilePart(val size: Long, val mtime: Long, val data: ByteArray)

/** A profile of an everyday browser on the computer. [mail]: the account it is signed in to, or empty. */
data class BrowserProfile(val id: String, val browser: String, val name: String, val mail: String)

class RemoteListing(val items: List<RemoteItem>, val parent: String?)

/**
 * One file transfer, shown in the transfers list. Progress fields are read by the UI.
 * [work] runs it on a session; a retry after a dropped connection runs it again on the device's new session,
 * and resumes from the partial file.
 */
class Transfer(val name: String, val upload: Boolean, val peerFp: String = "", val work: ((Session, Transfer) -> Unit)? = null) {
    @Volatile var cancel = CancelToken()
        private set
    val done = AtomicLong()
    /** How many times this transfer started. A retry (more than 0) resumes from the partial file. */
    @Volatile var attempts = 0
    /** The connection dropped in the middle: it continues by itself when the device connects again. */
    @Volatile var interrupted = false
    val canResume: Boolean get() = !active && work != null && (interrupted || asks || status.startsWith("שגיאה"))
    /** The number of a file that the computer's browser downloads for this phone (PROTOCOL.md section 7, "dl"). */
    @Volatile var pc: String? = null
    /** Such a file that is still on its way to the computer. Its [job], bringing it from there, comes after. */
    val onComputer: Boolean get() = pc != null && job == null
    /** It is on the computer, and waits for the user to say that it should come here. */
    @Volatile var asks = false
    /** The browser's screen shows it at the bottom. */
    @Volatile var web = false

    /** Runs once, when the transfer finally finished (true = succeeded). */
    @Volatile var after: ((Boolean) -> Unit)? = null
    /** For running it again after the app was closed; null when that isn't possible. */
    @Volatile var job: TransferJob? = null
    /** When it was added. */
    @Volatile var at = System.currentTimeMillis()
    /** The other device is sending it here, to this path. It is the one that goes on with it after a drop. */
    @Volatile var incoming: String? = null
    /** What the line says when such a file arrived. */
    @Volatile var doneStatus = "הושלם ✓"
    /** It finished successfully (set by whoever runs it). */
    @Volatile var succeeded = false

    /** Ready for another try. */
    fun restart() {
        cancel = CancelToken()
        succeeded = false
        interrupted = false
        asks = false
        active = true
        status = "ממתין"
    }

    /** Progress restarts here (0, or the part that arrived before an interruption). */
    fun setDone(v: Long) { done.set(v); lastDone = v }
    @Volatile var total = 0L
    @Volatile var status = "ממתין"
    @Volatile var linkKind = ""
    @Volatile var active = true
    /** Its turn came and it is moving data now (or about to), not only waiting in the queue. */
    val running: Boolean get() = active && (status == "מעביר…" || onComputer)
    @Volatile var resultPath: String? = null
    @Volatile var speed = 0L
    private var lastDone = 0L
    private var lastTime = System.currentTimeMillis()

    fun add(n: Int) { done.addAndGet(n.toLong()) }

    val percent: Float get() = if (total > 0) (done.get().toFloat() / total).coerceIn(0f, 1f) else 0f

    /** Called about once a second to update [speed] (bytes/second). */
    fun tick() {
        if (onComputer) return // the computer says how fast
        val now = System.currentTimeMillis()
        val dt = now - lastTime
        if (dt < 900) return
        val d = done.get()
        speed = ((d - lastDone) * 1000 / dt)
        lastDone = d
        lastTime = now
    }

    companion object {
        fun formatSize(b: Long): String = when {
            b < 1024 -> "$b בתים"
            b < 1024 * 1024 -> "%.1f ק״ב".format(b / 1024.0)
            b < 1024L * 1024 * 1024 -> "%.1f מ״ב".format(b / 1024.0 / 1024)
            else -> "%.2f ג״ב".format(b / 1024.0 / 1024 / 1024)
        }
    }
}

/** Client side of the file operations (PROTOCOL.md section 4). All calls block. */
object RemoteFs {
    /** [within]: for another app, which may reach only these folders. The computer checks it (PROTOCOL.md section 4). Needs "files". */
    fun list(s: Session, path: String, within: List<String>? = null): RemoteListing {
        val items = mutableListOf<RemoteItem>()
        var parent: String?
        while (true) {
            val res = s.request(JSONObject().put("op", "list").put("path", path).put("offset", items.size).only(within))
            parent = res.str("parent")
            items += items(res)
            if (res.bool("more") != true) break
        }
        return RemoteListing(items, parent)
    }

    private fun JSONObject.only(within: List<String>?): JSONObject = apply { if (within != null) put("within", JSONArray(within)) }

    private fun items(res: JSONObject): List<RemoteItem> {
        val arr = res.getJSONArray("items")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RemoteItem(o.getString("n"), o.getString("p"), o.getBoolean("d"), o.long("s"), o.long("m"))
        }
    }

    /** Files and folders whose name contains [q], under [path] and its subfolders (PROTOCOL.md section 4, "search"). */
    fun search(s: Session, path: String, q: String): SearchResult {
        if (!s.has("search")) throw RemoteException("unsupported", "במכשיר השני מותקנת גרסה בלי חיפוש. עדכן אותו.")
        val res = s.request(JSONObject().put("op", "search").put("path", path).put("q", q).put("max", 500), timeoutSec = 60)
        return SearchResult(items(res), res.bool("more") == true)
    }

    fun mkdir(s: Session, path: String) { s.request(JSONObject().put("op", "mkdir").put("path", path)) }

    fun rename(s: Session, from: String, to: String) {
        s.request(JSONObject().put("op", "rename").put("from", from).put("to", to))
    }

    fun delete(s: Session, paths: List<String>) {
        s.request(JSONObject().put("op", "delete").put("paths", JSONArray(paths)), timeoutSec = 300)
    }

    /**
     * Removes from the other side what was just copied from it: only to its recycle bin, and a folder only when no file is
     * left in it (PROTOCOL.md section 4, "delete" with "moved"). False when a folder stayed because it still has files.
     */
    fun deleteMoved(s: Session, paths: List<String>): Boolean =
        s.request(JSONObject().put("op", "delete").put("moved", true).put("paths", JSONArray(paths)), timeoutSec = 300).bool("left") != true

    /**
     * Opens a file or a folder on the other side's own screen (PROTOCOL.md section 4, "open"). The error "runs" says that the file is
     * a program or something like it: the user is asked, and then it is sent again with [run].
     */
    fun open(s: Session, path: String, run: Boolean = false) {
        s.request(JSONObject().put("op", "open").put("path", path).apply { if (run) put("run", true) })
    }

    /** Opens a site in the computer's everyday browser: in its [profile] (capability `profiles`), or as links open there usually. */
    fun openLink(s: Session, url: String, profile: BrowserProfile? = null) {
        s.request(JSONObject().put("op", "open").put("url", url).apply { if (profile != null) put("profile", profile.id) })
    }

    /** The profiles of the everyday browsers of the computer, the last used first (PROTOCOL.md section 4, "browser-profiles"). */
    fun browserProfiles(s: Session): List<BrowserProfile> {
        val a = s.request(JSONObject().put("op", "browser-profiles")).optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { BrowserProfile(it.optString("id"), it.optString("browser"), it.optString("name"), it.optString("mail")) }.filter { it.id.isNotEmpty() }
    }

    fun join(s: Session, dir: String, name: String): String {
        val sep = if (s.peerOs == "windows") '\\' else '/'
        return dir.trimEnd(sep) + sep + name
    }

    /**
     * A part of a file, and the size and date that the whole file has now. [len] 0: only those (PROTOCOL.md section 4, "read" with
     * "len"). Needs "files". The error "isdir" says that it is a folder.
     */
    fun readPart(s: Session, path: String, offset: Long, len: Int, within: List<String>? = null): FilePart {
        val data = java.io.ByteArrayOutputStream(len)
        val end = Promise<Unit>()
        val id = s.newId()
        s.expectStream(id, object : StreamSink {
            override fun onData(buf: ByteArray, off: Int, len2: Int) {
                if (data.size() + len2 > len) throw IOException("הגיע יותר ממה שהתבקש")
                data.write(buf, off, len2)
            }
            override fun onEnd(end2: JSONObject) { end.complete(Unit) }
            override fun onFail(why: String) { end.completeExceptionally(IOException(why)) }
        })
        try {
            val res = s.request(JSONObject().put("op", "read").put("path", path).put("offset", offset).put("len", len).only(within), id = id)
            try { end.get() } catch (e: ExecutionException) { throw e.cause ?: e }
            return FilePart(res.long("size"), res.long("m"), data.toByteArray())
        } catch (e: Exception) {
            s.cancel(id)
            throw e
        }
    }

    private class FileChanged : IOException("הקובץ השתנה")

    /**
     * Brings a remote file here. When [t] was interrupted before (a dropped connection), the partial file is kept
     * and only the rest is asked for (PROTOCOL.md section 4, "read" with "offset").
     */
    fun download(s: Session, remotePath: String, local: File, t: Transfer, expectSize: Long = -1, expectMtime: Long = -1) {
        local.parentFile?.mkdirs()
        if (Usb.usable(s, expectSize)) {
            try { downloadUsb(s, remotePath, local, t); return }
            catch (e: Exception) { usbFailed(s, t, expectSize, e) }
        }
        val part = File(local.path + ".btpart")
        var offset = if (t.attempts > 0 && expectSize > 0 && part.isFile) part.length() else 0L
        if (offset >= expectSize) offset = 0
        t.attempts++
        t.setDone(offset)
        val out = FileOutputStream(part, offset > 0)
        val end = Promise<Unit>()
        val id = s.newId()
        s.expectStream(id, FileSink(out, t::add, { end.complete(Unit) }, { end.completeExceptionally(IOException(it)) }))
        t.cancel.onCancel { s.cancel(id) }
        try {
            t.linkKind = s.dataLink.kind
            val res = s.request(JSONObject().put("op", "read").put("path", remotePath).put("offset", offset), id = id, cancel = t.cancel)
            t.total = res.long("size")
            val m = res.long("m")
            if (offset > 0 && (t.total != expectSize || (expectMtime > 0 && m != expectMtime))) throw FileChanged()
            try { end.get() } catch (e: ExecutionException) { throw e.cause ?: e }
            local.delete()
            if (!part.renameTo(local)) throw IOException("שמירת הקובץ נכשלה")
            if (m > 0) local.setLastModified(m)
            t.resultPath = local.path
            return
        } catch (e: Exception) {
            s.cancel(id)
            runCatching { end.get(10, TimeUnit.SECONDS) }
            // Keep what arrived for resuming, unless the user cancelled, the file changed, or nothing came.
            if (e is FileChanged || t.cancel.isCancelled || part.length() == 0L) part.delete()
            if (e !is FileChanged) throw e
        }
        // The file changed since the first try: start over.
        t.attempts = 0
        download(s, remotePath, local, t)
    }

    /**
     * The same download with the contents over the USB cable (PROTOCOL.md section 10): the computer puts the file in the
     * transfer folder, and it is moved from there. Always from the beginning, since the cable is fast.
     */
    private fun downloadUsb(s: Session, remotePath: String, local: File, t: Transfer) {
        val stage = Usb.stage ?: throw IOException("ההעברה בכבל לא זמינה")
        t.setDone(0)
        t.linkKind = "כבל"
        val ready = Promise<String>()
        val id = s.newId()
        s.expectStream(id, UsbSink({ ready.complete(it) }, { ready.completeExceptionally(IOException(it)) }))
        s.expectUsb(id) { stage.touch(); t.done.set(it) }
        t.cancel.onCancel { s.cancel(id) }
        var name: String? = null
        try {
            val res = s.request(JSONObject().put("op", "read").put("path", remotePath).put("offset", 0).put("usb", true), id = id, cancel = t.cancel)
            t.total = res.long("size")
            name = try { ready.get() } catch (e: ExecutionException) { throw e.cause ?: e }
            stage.take(name, t.total, local, t.cancel) { }
            val m = res.long("m")
            if (m > 0) local.setLastModified(m)
            // What an earlier try brought over the air isn't needed any more.
            if (t.attempts > 0) File(local.path + ".btpart").delete()
            t.done.set(t.total)
            t.resultPath = local.path
        } finally {
            s.forgetUsb(id)
            if (name == null) s.cancel(id) else stage.remove(name)
        }
    }

    /** The same upload with the contents over the USB cable: a copy is put in the transfer folder, and the computer takes it. */
    private fun uploadUsb(s: Session, open: () -> InputStream, size: Long, mtime: Long, remotePath: String, t: Transfer, inbox: Boolean,
                          overwrite: Boolean, within: List<String>?): String {
        val stage = Usb.stage ?: throw IOException("ההעברה בכבל לא זמינה")
        t.setDone(0)
        t.linkKind = "כבל · מכין את הקובץ"
        val id = s.newId()
        val done = s.expectDone(id)
        val work = s.expectUsb(id) { stage.touch(); t.done.set(it) }
        t.cancel.onCancel { s.cancel(id) }
        var name: String? = null
        var ok = false
        try {
            s.request(JSONObject().put("op", "write").put("path", remotePath).put("size", size).put("mtime", mtime)
                .put("overwrite", overwrite).put("inbox", inbox).put("resume", t.attempts > 0).put("usb", true).only(within), id = id, cancel = t.cancel)
            name = open().use { stage.put(it, size, t.cancel) { n -> s.sendUsb(id, n) } }
            t.linkKind = "כבל"
            s.sendEnd(id, JSONObject().put("ok", true).put("usb", name))
            val r = s.awaitUsbDone(done, work)
            Session.throwIfError(r)
            ok = true
            t.done.set(size)
            return (r.str("path") ?: remotePath).also { t.resultPath = it }
        } finally {
            if (!ok) s.cancel(id)
            s.forgetDone(id)
            s.forgetUsb(id)
            name?.let { stage.remove(it) }
        }
    }

    /** The cable didn't work: the file goes the usual way, unless the user cancelled or the whole connection is gone. */
    private fun usbFailed(s: Session, t: Transfer, size: Long, e: Exception) {
        if (t.cancel.isCancelled || s.closed) throw e
        t.setDone(0)
        t.linkKind = ""
        Usb.failed(s, size, e)
    }

    /**
     * Returns the path the file got on the other side (renamed if the name was taken).
     * A retry of an interrupted upload asks the other side to keep its partial file and sends only the rest.
     * [overwrite]: takes the place of the file that is there, once all of it arrived.
     */
    fun upload(s: Session, open: () -> InputStream, size: Long, mtime: Long, remotePath: String, t: Transfer, inbox: Boolean = false,
               overwrite: Boolean = false, within: List<String>? = null): String {
        t.total = size
        if (Usb.usable(s, size)) {
            try { return uploadUsb(s, open, size, mtime, remotePath, t, inbox, overwrite, within) }
            catch (e: Exception) { usbFailed(s, t, size, e) }
        }
        val resume = t.attempts > 0 && s.has("resume")
        t.attempts++
        t.setDone(0)
        val id = s.newId()
        val done = s.expectDone(id)
        try {
            val res = s.request(JSONObject().put("op", "write").put("path", remotePath).put("size", size)
                .put("mtime", mtime).put("overwrite", overwrite).put("inbox", inbox).put("resume", resume).only(within), id = id, cancel = t.cancel)
            val have = res.long("have")
            if (have < 0 || have > size) {
                // Start the next try from scratch.
                s.cancel(id)
                t.attempts = 0
                throw IOException("החלק שכבר הגיע לא מתאים לקובץ. נסה שוב.")
            }
            t.linkKind = s.dataLink.kind
            open().use { input ->
                if (have > 0) { skipFully(input, have); t.setDone(have) }
                s.streamOut(id, input, t::add, t.cancel)
            }
            val r = try { done.get(5, TimeUnit.MINUTES) } catch (e: ExecutionException) { throw e.cause ?: e }
            Session.throwIfError(r)
            return (r.str("path") ?: remotePath).also { t.resultPath = it }
        } finally {
            s.forgetDone(id)
        }
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val k = input.skip(left)
            if (k > 0) { left -= k; continue }
            val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("הקובץ קצר ממה שציפינו")
            left -= r
        }
    }
}

/**
 * Files already brought here for viewing. Copying or downloading the same file again (same size and date)
 * takes the local copy instead of sending it over the air a second time.
 */
object ViewCache {
    private val map = java.util.concurrent.ConcurrentHashMap<String, File>()
    private fun key(fp: String, i: RemoteItem) = "$fp|${i.path}|${i.size}|${i.mtime}"

    fun add(fp: String, i: RemoteItem, local: File) { map[key(fp, i)] = local }

    /** The local copy, or null when there is none (or it was cleaned up or changed). */
    fun find(fp: String, i: RemoteItem): File? {
        val f = map[key(fp, i)] ?: return null
        if (f.isFile && f.length() == i.size) return f
        map.remove(key(fp, i))
        return null
    }
}
