package com.btbridge.app.core

import java.io.File

/**
 * The pages that were opened in the phone's own browser (the fast way), which the computer's browser knows nothing of. Kept only on this
 * phone: each address once, with its last visit. [later] runs something in the background.
 */
class PhoneHistory(private val file: File, private val later: (() -> Unit) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    private class Page(var title: String, var at: Long, var count: Int)

    /** By address, the last visited at the end. Null: not read yet. */
    private var pages: LinkedHashMap<String, Page>? = null
    private var saving = false

    @Synchronized
    fun visit(url: String) {
        if (!BrowserPages.isWeb(url) || url.length > MOST_URL) return
        val all = all()
        val p = all.remove(url) ?: Page("", 0, 0)
        p.at = now()
        p.count++
        all[url] = p
        if (all.size > MOST) all.remove(all.keys.first())
        save()
    }

    /** The name of a page comes after the visit. */
    @Synchronized
    fun title(url: String, title: String) {
        val p = all()[url] ?: return
        val t = title.replace(Regex("\\s+"), " ").trim().take(300)
        if (t.isEmpty() || t == p.title) return
        p.title = t
        save()
    }

    /** The pages that have every word of [q] in their name or address, the newest first; [most] of them at most. */
    @Synchronized
    fun find(q: String, most: Int): Visits {
        val words = q.split(' ').filter { it.isNotEmpty() }
        val found = all().entries.reversed().filter { (url, p) -> words.all { p.title.contains(it, ignoreCase = true) || url.contains(it, ignoreCase = true) } }
        return Visits(found.take(most).map { (url, p) -> Visit(url, p.title, p.at) }, found.size > most)
    }

    @Synchronized fun remove(url: String) { if (all().remove(url) != null) save() }

    /** All that was visited since [at]; 0: everything. */
    @Synchronized fun clear(at: Long) { if (all().values.removeAll { it.at >= at }) save() }

    @get:Synchronized val isEmpty: Boolean get() = all().isEmpty()

    /** How much of the phone it takes. */
    val bytes: Long get() = file.length()

    private fun all(): LinkedHashMap<String, Page> = pages ?: LinkedHashMap<String, Page>().also { all ->
        val oldest = now() - DAYS * 24 * 3600_000L
        // One page in a line. A line that can't be read is left out, and not the whole list.
        runCatching {
            if (file.isFile) file.forEachLine { line ->
                val f = line.split('\t', limit = 4)
                val at = f[0].toLongOrNull()
                if (f.size == 4 && at != null && at >= oldest) all[f[2]] = Page(f[3], at, f[1].toIntOrNull() ?: 1)
            }
        }.onFailure { Log.w("history not read: ${it.message}") }
        pages = all
    }

    /** Two seconds from now, once for all that happens meanwhile. */
    private fun save() {
        if (saving) return
        saving = true
        later {
            Thread.sleep(SAVE_MS)
            val text = synchronized(this) {
                saving = false
                all().entries.joinToString("") { (url, p) -> "${p.at}\t${p.count}\t$url\t${p.title}\n" }
            }
            runCatching {
                synchronized(file) {
                    val tmp = File(file.path + ".tmp")
                    tmp.writeText(text)
                    if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) throw java.io.IOException("rename") }
                }
            }.onFailure { Log.w("history not saved: ${it.message}") }
        }
    }

    companion object {
        const val MOST = 5000
        const val DAYS = 90
        const val SAVE_MS = 2000L
        private const val MOST_URL = 2000

        /**
         * One list of what the phone and the computer have, by time, each address once. When one of them has older pages that didn't come yet,
         * the list ends where that one ends for now: otherwise they would later come in between those that are already shown.
         */
        fun merge(phone: Visits, computer: Visits): Visits {
            val until = maxOf(if (phone.more) phone.items.lastOrNull()?.at ?: 0 else 0, if (computer.more) computer.items.lastOrNull()?.at ?: 0 else 0)
            val all = (phone.items + computer.items).filter { it.at >= until }.sortedByDescending { it.at }
            val names = all.filter { it.title.isNotBlank() }.associate { it.url to it.title }
            return Visits(all.distinctBy { it.url }.map { if (it.title.isBlank() && it.url in names) Visit(it.url, names[it.url]!!, it.at, it.pc) else it },
                phone.more || computer.more)
        }
    }
}
