package com.btbridge.app

import android.annotation.SuppressLint
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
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
import com.btbridge.app.core.FilePart
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Log
import com.btbridge.app.core.RangeReader
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.ViewCache
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The connected computers in Android's own file picker, next to "Downloads", for every app that picks files with it. The apps don't
 * know the bridge: Android shows the folders, and gives the app only the file that the user picked. Off until it is turned on in the
 * settings. A document is "fingerprint|path on the computer"; an empty path is the list of drives and quick folders.
 *
 * Android calls these on background threads, so they may wait for the computer.
 */
class ComputerFiles : DocumentsProvider() {
    companion object {
        /** From this size it is worth looking for a faster link than Bluetooth. */
        private const val BIG = 5L * 1024 * 1024
        private const val FLAGS = Root.FLAG_SUPPORTS_SEARCH
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS)
        private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

        private fun authority(ctx: Context) = ctx.packageName + ".computer"

        private fun able(b: Bridge): List<Session> =
            if (!b.store.computerInPicker) emptyList() else b.sessions.value.filter { !it.closed && it.peerOs == "windows" && it.has("files") }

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

    private fun session(b: Bridge, fp: String): Session =
        able(b).firstOrNull { it.peerFp == fp } ?: throw FileNotFoundException("המחשב לא מחובר")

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
        val s = session(b, d.fp)
        val rows = Rows(projection ?: COLUMNS)
        if (d.path.isEmpty()) rows.add(documentId, b.displayName(s), true, 0, 0)
        else {
            val f = stat(s, d.path)
            rows.add(documentId, d.name, f == null, f?.size ?: 0, f?.mtime ?: 0)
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

    /** An error is shown in the picker itself, in place of the files. */
    private fun list(projection: Array<out String>?, fp: String, items: (Session) -> List<RemoteItem>): Rows {
        val rows = Rows(projection ?: COLUMNS)
        try {
            for (i in items(session(bridge(), fp))) rows.add(idOf(fp, i.path), i.name, i.isDir, i.size, i.mtime)
        } catch (e: Exception) {
            Log.w("computer in the picker, list: ${e.message}")
            rows.more = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, Heb.of(e)) }
        }
        return rows
    }

    // ------------------------------------------------------------------ reading

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = asked("open") {
        if (mode != "r") throw FileNotFoundException("קובץ שבמחשב נפתח כאן לקריאה בלבד")
        read(parse(documentId), signal)
    }

    private fun read(d: Doc, signal: CancellationSignal?): ParcelFileDescriptor {
        val b = bridge()
        val s = session(b, d.fp)
        val f = stat(s, d.path) ?: throw FileNotFoundException("זו תיקייה")
        Log.w("computer in the picker: an app reads a file of ${f.size} bytes")
        if (Build.VERSION.SDK_INT >= 26) {
            try { return stream(b, s, d, f) }
            catch (e: Exception) { Log.w("computer in the picker, no streaming: ${e.message}") }
        }
        return copy(b, s, d, f, signal)
    }

    /** The app gets a file whose contents come from the computer only as they are read, from any place in it. */
    @RequiresApi(26)
    @SuppressLint("NewApi")
    private fun stream(b: Bridge, s: Session, d: Doc, f: FilePart): ParcelFileDescriptor {
        val storage = context!!.service<StorageManager>() ?: throw IOException("no storage manager")
        // In the background: the reading begins over the link that there is, and the next pieces take the faster one.
        if (f.size > BIG) b.runInBackground { b.ensureFastLink(s) }
        val reader = RangeReader(f.size, { if (b.sessionFor(d.fp)?.hasWifi == true) 2 * 1024 * 1024 else 256 * 1024 }, b::runInBackground) { at, len ->
            // The connection that there is now, which may be another one than at the beginning.
            val p = RemoteFs.readPart(session(b, d.fp), d.path, at, len)
            if (p.size != f.size || p.mtime != f.mtime) throw IOException("הקובץ השתנה במחשב באמצע הקריאה")
            p.data
        }
        val thread = HandlerThread("computer-file").apply { start() }
        val source = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = f.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                try { reader.read(offset, size, data) }
                catch (e: Exception) {
                    Log.w("computer in the picker, read: ${e.message}")
                    throw ErrnoException("read", OsConstants.EIO)
                }
            override fun onRelease() { thread.quitSafely() }
        }
        try { return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, source, Handler(thread.looper)) }
        catch (e: Exception) { thread.quitSafely(); throw e }
    }

    /** Before Android 8 the whole file comes first, to the folder of files that were opened only for viewing. */
    private fun copy(b: Bridge, s: Session, d: Doc, f: FilePart, signal: CancellationSignal?): ParcelFileDescriptor {
        val item = RemoteItem(d.name, d.path, false, f.size, f.mtime)
        val here = ViewCache.find(d.fp, item) ?: File(b.store.newViewDir(), d.name).also { to ->
            val t = Transfer(d.name, upload = false, d.fp)
            signal?.setOnCancelListener { t.cancel.cancel() }
            if (f.size > BIG) b.ensureFastFiles(s)
            RemoteFs.download(s, d.path, to, t, f.size, f.mtime)
            ViewCache.add(d.fp, item, to)
        }
        return ParcelFileDescriptor.open(here, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
