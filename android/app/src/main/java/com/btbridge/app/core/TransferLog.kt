package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * What it takes to run a transfer again after the app was closed: the path on the other device, the file here (where a
 * download goes, or what an upload sends), and the size and date of the file it came from.
 */
class TransferJob(val remote: String, val local: String, val size: Long, val mtime: Long, val inbox: Boolean = false,
                  /** An upload that takes the place of the file that is there. */
                  val overwrite: Boolean = false) {
    /** The user asked to delete it from the computer when done. */
    @Volatile var move = false
}

/** One line of the list of transfers, as it is kept in the file. */
class SavedTransfer(
    val name: String, val upload: Boolean, val peerFp: String, val total: Long, val done: Long, val status: String,
    val succeeded: Boolean,
    /** It was waiting, running or interrupted. */
    val unfinished: Boolean,
    /** It started, so there may be a partial file to go on from. */
    val started: Boolean,
    val at: Long, val resultPath: String?, val job: TransferJob?,
    /** Where a file that the other device sent was going to. */
    val incoming: String?,
    /** [Transfer.pc] and [Transfer.asks]. */
    val pc: String? = null,
    val asks: Boolean = false,
)

/** The text that keeps the list of transfers, so it is still there after the app was closed. */
object TransferLog {
    /** How many finished ones are kept, and how many of those that still have to be done. */
    private const val KEEP = 200
    private const val KEEP_UNFINISHED = 1000

    /** The newest ones of [list], which is in the order of the screen: newest first. */
    fun write(list: List<Transfer>): String {
        val out = JSONArray()
        var finished = 0
        var waiting = 0
        for (t in list) {
            val unfinished = t.active || t.interrupted
            if (if (unfinished) waiting++ >= KEEP_UNFINISHED else finished++ >= KEEP) continue
            val o = JSONObject().put("name", t.name).put("upload", t.upload).put("fp", t.peerFp).put("total", t.total)
                .put("done", t.done.get()).put("status", t.status).put("ok", t.succeeded).put("unfinished", unfinished)
                .put("started", t.attempts > 0 || t.running).put("at", t.at)
            t.resultPath?.let { o.put("path", it) }
            t.incoming?.let { o.put("incoming", it) }
            t.pc?.let { o.put("pc", it) }
            if (t.asks) o.put("asks", true)
            t.job?.let {
                o.put("job", JSONObject().put("remote", it.remote).put("local", it.local).put("size", it.size)
                    .put("mtime", it.mtime).put("inbox", it.inbox).put("over", it.overwrite).put("move", it.move))
            }
            out.put(o)
        }
        return out.toString()
    }

    fun read(text: String): List<SavedTransfer> {
        val arr = JSONArray(text)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SavedTransfer(o.getString("name"), o.getBoolean("upload"), o.str("fp") ?: "", o.long("total"), o.long("done"),
                o.str("status") ?: "", o.bool("ok") == true, o.bool("unfinished") == true, o.bool("started") == true,
                o.long("at"), o.str("path"),
                o.optJSONObject("job")?.let { j ->
                    TransferJob(j.getString("remote"), j.getString("local"), j.long("size"), j.long("mtime"), j.bool("inbox") == true, j.bool("over") == true)
                        .apply { move = j.bool("move") == true }
                },
                o.str("incoming"), o.str("pc"), o.bool("asks") == true)
        }
    }
}
