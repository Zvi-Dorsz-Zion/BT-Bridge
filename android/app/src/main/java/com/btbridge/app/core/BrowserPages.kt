package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/** A bookmark ([url] is set) or a folder of them. [local]: a folder kept only on the computer, not in the account. */
class Mark(val id: String, val title: String, val url: String?, val items: List<Mark>, val local: Boolean)

class Marks(val folders: List<Mark>, val account: Boolean, val more: Boolean)

/** A page of the history, or a closed tab. [at]: milliseconds since 1970, 0 when not known. [pc]: it was in the computer's browser. */
class Visit(val url: String, val title: String, val at: Long, val pc: Boolean = false)

class Visits(val items: List<Visit>, val more: Boolean)

/** Another device of the account, and the tabs open there. */
class OtherDevice(val name: String, val at: Long, val tabs: List<Visit>)

class RecentTabs(val closed: List<Visit>, val devices: List<OtherDevice>)

/**
 * A file that the browser downloaded, on the computer. [state]: "run", "done", "fail", or "gone" when it isn't there any
 * more. [mtime] is the file's own date.
 */
class Download(val name: String, val path: String, val url: String, val at: Long, val state: String, val size: Long, val got: Long, val mtime: Long,
               /** Its number for the computer, and bytes in a second now. Only from a computer with "dl". */
               val id: String = "", val speed: Long = 0) {
    /** The file on the computer, as the file screens know it. */
    val item: RemoteItem get() = RemoteItem(name, path, false, size, mtime)
}

enum class Safety { Secure, NotSecure, Unknown }

/** The page that the browser's screen is around ("page" in "screen-info", PROTOCOL.md section 7). [mobile]: its site was asked for as a phone.
 * [away]: the tab is on the computer at a page that can't be shown (the browser's settings, for example), and what is seen here is from before it. */
data class PageState(val back: Boolean = false, val forward: Boolean = false, val loading: Boolean = false, val secure: String = "", val mobile: Boolean = false,
                     val away: Boolean = false) {
    /** Is the connection to [url] safe? By what the browser says; an older computer says nothing, and then by the address. */
    fun safety(url: String): Safety = when {
        url.startsWith("http://", ignoreCase = true) || secure.startsWith("insecure") -> Safety.NotSecure
        !url.startsWith("https://", ignoreCase = true) -> Safety.Unknown
        secure == "secure" || secure.isEmpty() -> Safety.Secure
        else -> Safety.Unknown
    }

    companion object {
        fun of(o: JSONObject) = PageState(o.optBoolean("back"), o.optBoolean("fwd"), o.optBoolean("load"), o.optString("sec"), o.optBoolean("mobile"), o.optBoolean("away"))
    }
}

/** "Find in page": the text, how many places have it ([more]: at least), and which one is shown, from 1. */
class Found(val text: String, val count: Int, val at: Int, val more: Boolean) {
    companion object {
        fun of(o: JSONObject) = Found(o.optString("q"), o.optInt("n"), o.optInt("i"), o.optBoolean("more"))
    }
}

/** A list of the page that was tapped. The place of an item in [items] is its number for the computer. */
class Choices(val selected: Int, val items: List<Choice>) {
    companion object {
        fun of(o: JSONObject): Choices {
            val a = o.optJSONArray("items") ?: JSONArray()
            return Choices(o.optInt("i", -1), (0 until a.length()).map { i ->
                val c = a.optJSONObject(i) ?: JSONObject()
                Choice(c.optString("t"), !c.optBoolean("off"), c.optBoolean("hide"))
            })
        }
    }
}

class Choice(val text: String, val enabled: Boolean, val hidden: Boolean)

/**
 * The bookmarks, history and recent tabs of the computer's separate browser (PROTOCOL.md section 7, "pages").
 * The requests are blocking.
 */
object BrowserPages {
    fun bookmarks(s: Session): Marks = marks(s.request(JSONObject().put("op", "pages").put("what", "bookmarks")))

    fun history(s: Session, q: String, offset: Int): Visits =
        s.request(JSONObject().put("op", "pages").put("what", "history").put("q", q).put("offset", offset))
            .let { Visits(visits(it.optJSONArray("items")), it.optBoolean("more")) }

    fun recent(s: Session): RecentTabs = recent(s.request(JSONObject().put("op", "pages").put("what", "recent")))

    fun downloads(s: Session): List<Download> =
        objects(s.request(JSONObject().put("op", "pages").put("what", "downloads")).optJSONArray("items")).map { download(it) }

    fun download(o: JSONObject) = Download(o.optString("name"), o.optString("path"), o.optString("url"), o.optLong("at"),
        o.optString("state"), o.optLong("size"), o.optLong("got"), o.optLong("m"), o.optString("id"), o.optLong("speed"))

    /** Returns false when the page was already in the bookmarks. */
    fun add(s: Session, url: String, title: String): Boolean =
        !s.request(JSONObject().put("op", "bookmark").put("url", url).put("title", title)).optBoolean("had")

    fun remove(s: Session, m: Mark) {
        s.request(JSONObject().put("op", "bookmark").put("remove", m.id).put("url", m.url ?: return))
    }

    fun marks(o: JSONObject) = Marks(markList(o.optJSONArray("items")), o.optBoolean("account"), o.optBoolean("more"))

    fun recent(o: JSONObject) = RecentTabs(
        visits(o.optJSONArray("closed")),
        objects(o.optJSONArray("devices")).map { OtherDevice(it.optString("name"), it.optLong("at"), visits(it.optJSONArray("tabs"))) },
    )

    private fun markList(a: JSONArray?): List<Mark> = objects(a).mapNotNull { o ->
        val url = o.optString("url")
        if (url.isNotEmpty() && !isWeb(url)) null
        else Mark(o.optString("id"), o.optString("title"), url.ifEmpty { null }, markList(o.optJSONArray("items")), o.optBoolean("local"))
    }

    private fun visits(a: JSONArray?) = objects(a).map { Visit(it.optString("url"), it.optString("title"), it.optLong("at"), pc = true) }.filter { isWeb(it.url) }

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    fun isWeb(url: String) = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** The bookmarks, in all the folders, that have every word of [q] in their name or address. */
    fun find(folders: List<Mark>, q: String): List<Mark> {
        val words = q.split(' ').filter { it.isNotEmpty() }
        val found = ArrayList<Mark>()
        fun look(list: List<Mark>) {
            for (m in list) {
                if (m.url == null) look(m.items)
                else if (words.all { m.title.contains(it, ignoreCase = true) || m.url.contains(it, ignoreCase = true) }) found.add(m)
            }
        }
        if (words.isNotEmpty()) look(folders)
        return found
    }

    /** How long before [now] it was, or "" when not known. */
    fun ago(at: Long, now: Long): String {
        val min = (now - at) / 60_000
        return when {
            at <= 0 -> ""
            min < 1 -> "עכשיו"
            min < 60 -> if (min == 1L) "לפני דקה" else "לפני $min דקות"
            min < 24 * 60 -> (min / 60).let { if (it == 1L) "לפני שעה" else if (it == 2L) "לפני שעתיים" else "לפני $it שעות" }
            else -> (min / (24 * 60)).let { if (it == 1L) "לפני יום" else if (it == 2L) "לפני יומיים" else "לפני $it ימים" }
        }
    }

    /** What to show under a page's name: the site, without what is the same everywhere. */
    fun site(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@').removePrefix("www.")
}
