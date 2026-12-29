package com.btbridge.app

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream

/** A local file picked through the system picker (SAF). */
class PickedFile(val name: String, val size: Long, val mtime: Long, val relDir: String, val open: () -> InputStream)

object LocalFiles {
    fun fromUri(ctx: Context, uri: Uri): PickedFile {
        var name = uri.lastPathSegment ?: "file"
        var size = 0L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        // Some apps don't tell the size: without it progress stays at 0 and an interrupted upload can't resume.
        if (size <= 0) size = sizeOf(ctx, uri)
        val mtime = runCatching {
            ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull() ?: System.currentTimeMillis()
        return PickedFile(name, size, mtime, "") { ctx.contentResolver.openInputStream(uri) ?: error("לא ניתן לפתוח את $name") }
    }

    /** The same as [walkTree], for a folder that was picked in Android 4.4 ([rememberOldFolderPicker]). */
    fun walkFolder(root: File): Pair<String, List<PickedFile>> = root.name to root.walk().filter { it.isFile }.map { f ->
        PickedFile(f.name, f.length(), f.lastModified(), f.parentFile!!.relativeTo(root).path) { f.inputStream() }
    }.toList()

    /** All files under a tree picked with OpenDocumentTree, with their folder paths relative to it. */
    fun walkTree(ctx: Context, tree: Uri): Pair<String, List<PickedFile>> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = ctx.contentResolver.query(
            DocumentsContract.buildDocumentUriUsingTree(tree, rootId),
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "תיקייה"
        val out = mutableListOf<PickedFile>()
        fun walk(docId: String, rel: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            ctx.contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            ), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, if (rel.isEmpty()) name else "$rel/$name")
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val size = if (c.isNull(3) || c.getLong(3) <= 0) sizeOf(ctx, uri) else c.getLong(3)
                        val mtime = if (c.isNull(4)) System.currentTimeMillis() else c.getLong(4)
                        out += PickedFile(name, size, mtime, rel) { ctx.contentResolver.openInputStream(uri) ?: error("לא ניתן לפתוח את $name") }
                    }
                }
            }
        }
        walk(rootId, "")
        return rootName to out
    }

    /** The size from the file itself, when the provider didn't report it (0 when it really can't be found). */
    fun sizeOf(ctx: Context, uri: Uri): Long {
        runCatching {
            val afd = ctx.contentResolver.openAssetFileDescriptor(uri, "r")
            try {
                val n = afd?.length ?: -1
                if (n > 0) return n
            } finally {
                runCatching { afd?.close() }
            }
        }
        runCatching {
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            try {
                val n = pfd?.statSize ?: -1
                if (n > 0) return n
            } finally {
                runCatching { pfd?.close() }
            }
        }
        return 0
    }

    /** Before Android 8.0 "unknown apps" is one switch for the whole phone, and the installer asks by itself. */
    fun canInstallApps(ctx: Context): Boolean = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /**
     * Opens a file in another app. This app is also in "open with" (it sends the file to a computer), so when it is the
     * only one that takes the file, the system's list is shown without it: opening a file must not end up sending it.
     */
    fun viewIntent(ctx: Context, uri: Uri, mime: String): Intent {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val takers = ctx.packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
        if (Build.VERSION.SDK_INT < 24 || takers.any { it.activityInfo.packageName != ctx.packageName }) return i
        return Intent.createChooser(i, "פתח באמצעות").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(ComponentName(ctx, ShareActivity::class.java)))
    }

    /** The address of a file of ours for another app. */
    fun uriFor(ctx: Context, f: File): Uri =
        if (OldAndroid.here && f.extension.equals("apk", true)) OldAndroid.installerUri(ctx, f)
        else FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)

    fun open(ctx: Context, f: File) {
        if (!f.exists()) {
            Toast.makeText(ctx, "הקובץ כבר נמחק. אפשר לפתוח אותו שוב מהסייר.", Toast.LENGTH_LONG).show()
            return
        }
        val uri = uriFor(ctx, f)
        val ext = f.extension.lowercase()
        if (ext == "apk" && !canInstallApps(ctx)) {
            // Android hands an APK to the installer only after "install unknown apps" was allowed for us.
            Toast.makeText(ctx, "כדי להתקין, אשר \"התקנת אפליקציות לא מוכרות\" לגשר בלוטוס, חזור והקש שוב על הקובץ", Toast.LENGTH_LONG).show()
            ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val mime = if (ext == "apk") "application/vnd.android.package-archive"
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val i = viewIntent(ctx, uri, mime).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) }
        catch (e: ActivityNotFoundException) { Toast.makeText(ctx, "אין אפליקציה שפותחת את הקובץ הזה", Toast.LENGTH_SHORT).show() }
    }

    /** A free name for a new download. An interrupted download keeps its name, since it goes on into the same file. */
    fun unique(f: File): File = com.btbridge.app.core.FileService.uniqueFile(f) { it.exists() || App.bridge.isDownloading(it) }
}
