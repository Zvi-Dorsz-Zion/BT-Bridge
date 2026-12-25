package com.btbridge.app

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.btbridge.app.core.FileAsk
import com.btbridge.app.core.FilePart
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Log
import com.btbridge.app.core.RangeReader
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.TransferJob
import com.btbridge.app.core.ViewCache
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The connected computers in Android's own file picker, next to "Downloads", for every app that picks files with it. The apps don't
 * know the bridge: Android shows the folders, and gives the app only the file that the user picked. Off until it is turned on in the
 * settings. An app can also save a new file on the computer, but not change or delete what was there before. A document is "fingerprint|path on the computer"; an empty path is the list of drives and quick folders.
 *
 * Android calls these on background threads, so they may wait for the computer.
 */
class ComputerFiles : DocumentsProvider() {
    companion object {
        private const val FLAGS = Root.FLAG_SUPPORTS_SEARCH or Root.FLAG_SUPPORTS_CREATE
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS)
        private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

        private fun authority(ctx: Context) = ctx.packageName + ".computer"

        private fun able(b: Bridge): List<Session> = if (!b.store.computerInPicker) emptyList() else computers(b)
        private fun computers(b: Bridge) = b.sessions.value.filter { !it.closed && it.peerOs == "windows" && it.has("files") }

        /** What the user picked for an app that works through the bridge ([AppPickActivity]). It may be read also when the picker is off. */
        private val picked: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

        fun pick(ctx: Context, s: Session, path: String): Uri {
            val id = "${s.peerFp}|$path"
            synchronized(picked) {
                picked += id
                while (picked.size > 1000) picked.remove(picked.first())
            }
            return DocumentsContract.buildDocumentUri(authority(ctx), id)
        }

        private var told: List<String> = emptyList()

        /** Computers came or went, or the setting changed: the picker shows it, also when it is open. */
        fun changed(ctx: Context, b: Bridge) {
            synchronized(this) {
                val now = able(b).map { it.peerFp }.sorted()
                if (now == told) return
                told = now
            }
            runCatching { ctx.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(ctx)), null) }
                .onFailure { Log.w("computer in the picker: ${it.message}") }
        }

        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

        /** Files that were saved here and are still on their way to the computer: whoever reads them again gets these. */
        private val saving = ConcurrentHashMap<String, File>()

        /** Where Android says that an app finished writing. */
        private val saver: Handler by lazy { Handler(HandlerThread("computer-save").apply { start() }.looper) }
    }

    private class Doc(val fp: String, val path: String) {
        val name: String get() = path.trimEnd('\\').substringAfterLast('\\')
    }

    private class Rows(columns: Array<out String>) : MatrixCursor(columns) {
        /** MatrixCursor can hold these by itself only from Android 6. */
        var more: Bundle = Bundle.EMPTY
        override fun getExtras(): Bundle = more

        fun add(id: String, name: String, dir: Boolean, size: Long, mtime: Long, flags: Int = 0) {
            newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
                .add(Document.COLUMN_MIME_TYPE, if (dir) Document.MIME_TYPE_DIR else mimeOf(name))
                .add(Document.COLUMN_SIZE, if (dir) null else size)
                .add(Document.COLUMN_LAST_MODIFIED, mtime.takeIf { it > 0 })
                .add(Document.COLUMN_FLAGS, flags)
        }
    }

    override fun onCreate() = true

    /** Android starts a provider a moment before the app itself, and may already ask it something. */
    private fun bridge(): Bridge {
        repeat(200) { if (App.ready) return App.bridge; Thread.sleep(50) }
        throw FileNotFoundException("גשר בלוטוס עוד לא מוכן")
    }

    /** The computer of a document (or of a root, which is only the fingerprint). */
    private fun session(b: Bridge, id: String): Session =
        (if (id in picked) computers(b) else able(b)).firstOrNull { it.peerFp == parse(id).fp } ?: throw FileNotFoundException("המחשב לא מחובר")

    private fun parse(id: String) = Doc(id.substringBefore('|'), id.substringAfter('|', ""))
    private fun idOf(fp: String, path: String) = "$fp|$path"

    /** The size and date of a file, or null for a folder. */
    private fun stat(s: Session, path: String): FilePart? =
        try { RemoteFs.readPart(s, path, 0, 0) }
        catch (e: RemoteException) { if (e.code == "isdir") null else throw e }

    /** Android passes only some kinds of errors on to the app that asked. */
    private fun <T> asked(what: String, f: () -> T): T =
        try { f() }
        catch (e: FileNotFoundException) { throw e }
        catch (e: Exception) {
            Log.w("computer in the picker, $what: ${e.message}")
            throw FileNotFoundException(Heb.of(e))
        }

    // ------------------------------------------------------------------ what there is

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        val b = runCatching { bridge() }.getOrNull() ?: return c
        for (s in able(b)) c.newRow().add(Root.COLUMN_ROOT_ID, s.peerFp).add(Root.COLUMN_DOCUMENT_ID, idOf(s.peerFp, ""))
            .add(Root.COLUMN_TITLE, b.displayName(s)).add(Root.COLUMN_SUMMARY, "המחשב, דרך גשר בלוטוס")
            .add(Root.COLUMN_ICON, R.mipmap.ic_launcher).add(Root.COLUMN_FLAGS, FLAGS)
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = asked("document") {
        val b = bridge()
        val d = parse(documentId)
        val s = session(b, documentId)
        val rows = Rows(projection ?: COLUMNS)
        val here = saving[documentId]?.takeIf { it.isFile }
        if (d.path.isEmpty()) rows.add(documentId, b.displayName(s), true, 0, 0)
        else if (here != null) rows.add(documentId, d.name, false, here.length(), here.lastModified(), Document.FLAG_SUPPORTS_WRITE)
        else {
            val f = stat(s, d.path)
            rows.add(documentId, d.name, f == null, f?.size ?: 0, f?.mtime ?: 0, flags(f == null, documentId in b.store.madeInPicker()))
        }
        rows
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val d = parse(parentDocumentId)
        return list(projection, d.fp) { RemoteFs.list(it, d.path).items }.apply {
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(context!!), parentDocumentId))
        }
    }

    /** In the user's own folder on the computer and under it, like the search of the explorer. */
    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor =
        list(projection, rootId) { RemoteFs.search(it, "", query).items }

    private fun flags(dir: Boolean, made: Boolean) =
        if (dir) Document.FLAG_DIR_SUPPORTS_CREATE else if (made) Document.FLAG_SUPPORTS_WRITE else 0

    /** An error is shown in the picker itself, in place of the files. */
    private fun list(projection: Array<out String>?, fp: String, items: (Session) -> List<RemoteItem>): Rows {
        val rows = Rows(projection ?: COLUMNS)
        try {
            val b = bridge()
            val made = b.store.madeInPicker().toSet()
            for (i in items(session(b, fp))) {
                val id = idOf(fp, i.path)
                rows.add(id, i.name, i.isDir, i.size, i.mtime, flags(i.isDir, id in made))
            }
        } catch (e: Exception) {
            Log.w("computer in the picker, list: ${e.message}")
            rows.more = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, Heb.of(e)) }
        }
        return rows
    }

    // ------------------------------------------------------------------ reading

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = asked("open") {
        if (mode == "r") read(documentId, signal) else write(documentId, mode, signal)
    }

    private fun read(id: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val d = parse(id)
        val b = bridge()
        val s = session(b, id)
        saving[id]?.takeIf { it.isFile }?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        return ComputerReading.open(context!!, b, s, d.path, null, signal) { session(b, id) }.second
    }

    // ------------------------------------------------------------------ saving

    /** "Save here" in the picker, or a new folder. The file is made at once, empty, so that its name is taken; what the app writes comes after it. */
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String = asked("create") {
        val d = parse(parentDocumentId)
        val b = bridge()
        val s = session(b, parentDocumentId)
        if (d.path.isEmpty()) throw FileNotFoundException("כאן אי אפשר לשמור. צריך להיכנס לתיקייה או לכונן.")
        val id = if (mimeType == Document.MIME_TYPE_DIR) {
            val at = RemoteFs.join(s, d.path, FileAsk.plainName(displayName))
            RemoteFs.mkdir(s, at)
            idOf(d.fp, at)
        } else {
            val name = withEnding(FileAsk.plainName(displayName), mimeType)
            // When the name is taken the computer chooses another one, "name (1)".
            val at = RemoteFs.upload(s, { ByteArray(0).inputStream() }, 0, System.currentTimeMillis(), RemoteFs.join(s, d.path, name),
                Transfer(name, upload = true, d.fp))
            idOf(d.fp, at).also { b.store.addMadeInPicker(it) }
        }
        refresh(parentDocumentId)
        id
    }

    /** Some apps give a name without its ending, and count on the kind of the file. */
    private fun withEnding(name: String, mime: String): String {
        val types = MimeTypeMap.getSingleton()
        if (types.hasExtension(name.substringAfterLast('.', "").lowercase())) return name
        val ending = types.getExtensionFromMimeType(mime) ?: return name
        return if (mime == "application/octet-stream" || name.endsWith(".$ending", ignoreCase = true)) name else "$name.$ending"
    }

    private fun refresh(folder: String) {
        context!!.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(context!!), folder), null)
    }

    /**
     * The app writes to a copy here, and when it closes it the copy goes to the computer, as one of the transfers: so it also goes on
     * after a dropped connection. The file on the computer is replaced only once all of it arrived.
     */
    private fun write(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val d = parse(id)
        val b = bridge()
        val s = session(b, id)
        if (id !in b.store.madeInPicker()) throw FileNotFoundException("אפשר לשמור במחשב רק קובץ חדש")
        val how = ParcelFileDescriptor.parseMode(mode)
        val to = File(b.newShareDir(), d.name)
        try {
            // It adds to what is there, or changes a part of it.
            if (how and ParcelFileDescriptor.MODE_TRUNCATE == 0) {
                val waiting = saving[id]?.takeIf { it.isFile }
                if (waiting != null) waiting.copyTo(to)
                else stat(s, d.path)?.let { f ->
                    if (f.size > 0) RemoteFs.download(s, d.path, to, Transfer(d.name, upload = false, d.fp).also { t ->
                        signal?.setOnCancelListener { t.cancel.cancel() }
                    }, f.size, f.mtime)
                }
            }
            return ParcelFileDescriptor.open(to, how or ParcelFileDescriptor.MODE_CREATE, saver) { e ->
                if (e == null) send(b, id, d, to)
                else {
                    // The app was closed in the middle of writing, so this isn't the whole file.
                    Log.w("computer in the picker, write: $e")
                    to.parentFile?.deleteRecursively()
                    notSaved(b, d, "האפליקציה ששמרה אותו לא סיימה")
                }
            }
        } catch (e: Exception) {
            to.parentFile?.deleteRecursively()
            throw e
        }
    }

    private fun send(b: Bridge, id: String, d: Doc, from: File) {
        val size = from.length()
        val mtime = System.currentTimeMillis()
        saving[id] = from
        val t = Transfer(d.name, upload = true, d.fp) { s, t ->
            if (size > ComputerReading.BIG) b.ensureFastFiles(s)
            RemoteFs.upload(s, { from.inputStream() }, size, mtime, d.path, t, overwrite = true)
        }
        t.job = TransferJob(d.path, from.path, size, mtime, overwrite = true)
        b.queue(t) { ok ->
            // Not when it was saved again meanwhile.
            saving.remove(id, from)
            // The copy stays for "continue" after an error.
            if (ok || t.cancel.isCancelled) from.parentFile?.deleteRecursively()
            if (ok) refresh(idOf(d.fp, d.path.substringBeforeLast('\\').let { if (it.endsWith(':')) it + '\\' else it }))
            else if (!t.cancel.isCancelled) notSaved(b, d, t.status.removePrefix("שגיאה: "))
        }
    }

    /** The app that saved it already thinks that all is well. */
    private fun notSaved(b: Bridge, d: Doc, why: String) {
        b.notices.tryEmit(Bridge.Notice(App.CHANNEL_FILES, "\"${d.name}\" לא נשמר במחשב: $why"))
    }
}

/** A file on the computer as another app reads it: from any place, without bringing all of it first. */
object ComputerReading {
    /** From this size it is worth looking for a faster link than Bluetooth. */
    const val BIG = 5L * 1024 * 1024

    /**
     * What the file is now, and the open file. [within]: the only folders that the app may reach (null: the user picked this very
     * file). [now] gives the computer's connection at every step, and throws when the app may not read any more. Blocking.
     */
    fun open(ctx: Context, b: Bridge, s: Session, path: String, within: List<String>?, signal: CancellationSignal?, now: () -> Session): Pair<FilePart, ParcelFileDescriptor> {
        val f = RemoteFs.readPart(s, path, 0, 0, within)
        Log.w("another app reads a file of ${f.size} bytes on ${s.peerName}")
        if (Build.VERSION.SDK_INT >= 26) {
            try { return f to stream(ctx, b, s, path, f, within, now) }
            catch (e: Exception) { Log.w("reading for another app, no streaming: ${e.message}") }
        }
        return f to copy(b, s, path, f, signal)
    }

    /** The contents come from the computer only as they are read. */
    @RequiresApi(26)
    private fun stream(ctx: Context, b: Bridge, s: Session, path: String, f: FilePart, within: List<String>?, now: () -> Session): ParcelFileDescriptor {
        val storage = ctx.service<StorageManager>() ?: throw IOException("no storage manager")
        // In the background: the reading begins over the link that there is, and the next pieces take the faster one.
        if (f.size > BIG) b.runInBackground { b.ensureFastLink(s) }
        val reader = RangeReader(f.size, { if (b.sessionFor(s.peerFp)?.hasWifi == true) 2 * 1024 * 1024 else 256 * 1024 }, b::runInBackground) { at, len ->
            // The connection that there is now, which may be another one than at the beginning.
            val p = RemoteFs.readPart(now(), path, at, len, within)
            if (p.size != f.size || p.mtime != f.mtime) throw IOException("הקובץ השתנה במחשב באמצע הקריאה")
            p.data
        }
        val thread = HandlerThread("computer-file").apply { start() }
        val source = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = f.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                try { reader.read(offset, size, data) }
                catch (e: Exception) {
                    Log.w("reading for another app: ${e.message}")
                    throw ErrnoException("read", OsConstants.EIO)
                }
            override fun onRelease() { thread.quitSafely() }
        }
        try { return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, source, Handler(thread.looper)) }
        catch (e: Exception) { thread.quitSafely(); throw e }
    }

    /**
     * Before Android 8 the whole file comes first, to the folder of files that were opened only for viewing. The computer has just
     * checked the path ([open]).
     */
    private fun copy(b: Bridge, s: Session, path: String, f: FilePart, signal: CancellationSignal?): ParcelFileDescriptor {
        val name = path.substringAfterLast('\\')
        val item = RemoteItem(name, path, false, f.size, f.mtime)
        val here = ViewCache.find(s.peerFp, item) ?: File(b.store.newViewDir(), name).also { to ->
            val t = Transfer(name, upload = false, s.peerFp)
            signal?.setOnCancelListener { t.cancel.cancel() }
            if (f.size > BIG) b.ensureFastFiles(s)
            RemoteFs.download(s, path, to, t, f.size, f.mtime)
            ViewCache.add(s.peerFp, item, to)
        }
        return ParcelFileDescriptor.open(here, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
