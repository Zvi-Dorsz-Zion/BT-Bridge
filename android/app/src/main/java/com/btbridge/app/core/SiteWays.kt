package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap

/**
 * What was chosen for one site ([WebAddress.siteOf]).
 * [way]: how it always opens. [BrowserWay.AUTO]: as if no list had it. Null: nothing was chosen.
 * [own]: chosen as a rule, in the menu or in the settings. Otherwise the site only once moved to the computer's browser, and moving
 * it back by hand ends that.
 * [film]: only for its pages with something that a live copy can't show ([Missing]).
 * [at]: when, in the phone's time. An empty one stays, so that a removal also reaches the other copy of the list.
 */
data class SiteWay(val way: BrowserWay? = null, val own: Boolean = false, val film: BrowserWay? = null, val at: Long = 0) {
    val empty: Boolean get() = way == null && film == null

    fun json(site: String): JSONObject = JSONObject().put("s", site).put("at", at).apply {
        way?.let { put("w", it.id) }
        if (own) put("own", true)
        film?.let { put("f", it.id) }
    }

    /** The same text on both sides (SiteWays.cs): the tag of the list is made of these. */
    fun line(site: String) = "$site|${way?.id ?: ""}|${if (own) 1 else 0}|${film?.id ?: ""}|$at\n"

    companion object {
        private fun way(id: String?) = BrowserWay.entries.firstOrNull { it.id == id }

        fun of(o: JSONObject) = SiteWay(way(o.str("w")), o.optBoolean("own"), way(o.str("f")), o.optLong("at"))
    }
}

/**
 * The sites with a way of their own. The phone keeps the list, and every known computer has a copy of it (PROTOCOL.md section 4,
 * "sites"). [text]: what [keep] got the last time.
 */
class SiteWays(text: String?, private val keep: (String) -> Unit) {
    private val all = TreeMap<String, SiteWay>()

    init {
        if (text != null) runCatching {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { o -> o.str("s")?.takeIf { valid(it) }?.let { all[it] = SiteWay.of(o) } }
        }.onFailure { Log.w("site ways: ${it.message}") }
    }

    /** Null: nothing was ever chosen for it. */
    @Synchronized fun of(site: String): SiteWay? = all[site]

    /** Without the removed ones, by name. */
    @Synchronized fun list(): List<Pair<String, SiteWay>> = all.filter { !it.value.empty }.map { it.key to it.value }

    /** Returns whether anything changed. The time is always later than that of the choice before, also when the clock was moved back. */
    @Synchronized
    fun set(site: String, now: Long = System.currentTimeMillis(), change: (SiteWay) -> SiteWay): Boolean {
        if (!valid(site)) return false
        val before = all[site] ?: SiteWay()
        val after = change(before).copy(at = before.at)
        if (after == before) return false
        all[site] = after.copy(at = maxOf(now, before.at + 1))
        save()
        return true
    }

    /** Changes when any choice does. */
    @Synchronized fun tag(): String = tagOf(all)

    @Synchronized fun json(sites: Collection<String>? = null): JSONArray =
        JSONArray().apply { for ((s, w) in all) if (sites == null || s in sites) put(w.json(s)) }

    /**
     * Takes from the computer's copy what is newer there. Returns the sites of which this side has the newer choice, or the only one:
     * the computer still needs those.
     */
    @Synchronized
    fun merge(theirs: JSONArray): Set<String> {
        val mine = all.keys.toMutableSet()
        var changed = false
        for (i in 0 until theirs.length()) {
            val o = theirs.optJSONObject(i) ?: continue
            val site = o.str("s")?.takeIf { valid(it) } ?: continue
            val w = SiteWay.of(o)
            val now = all[site]
            if (now == null || newer(site, w, now)) { all[site] = w; changed = true; mine -= site }
            else if (w == now) mine -= site
        }
        if (changed) save()
        return mine
    }

    private fun save() = keep(json().toString())

    companion object {
        private val name = Regex("[\\p{L}\\p{N}._:-]{1,253}")
        fun valid(site: String) = name.matches(site)

        private val inside = setOf("local", "localhost", "localdomain", "lan", "internal", "intranet", "home", "corp", "private", "arpa", "test", "example", "invalid", "onion")

        /** A site on the internet, and not an address inside someone's network: only such a one may be offered to others. The computer checks the same (SharedSites.cs). */
        fun isPublic(site: String): Boolean {
            val parts = site.split('.')
            return valid(site) && ':' !in site && parts.size >= 2 && parts.none { it.isEmpty() } && !parts.last().all { it in '0'..'9' } && parts.last() !in inside
        }

        /** The shared list as it came from the computer: the site and its way. */
        fun shared(text: String?): Map<String, BrowserWay> = runCatching {
            val o = JSONObject(text ?: return emptyMap())
            val all = HashMap<String, BrowserWay>()
            for (site in o.keys()) BrowserWay.entries.firstOrNull { it.id == o.optString(site) && it != BrowserWay.AUTO }?.let { if (valid(site)) all[site] = it }
            all
        }.getOrDefault(emptyMap())

        /** The last change wins. Two of the same moment: the same one on both sides. */
        fun newer(site: String, a: SiteWay, b: SiteWay) = if (a.at != b.at) a.at > b.at else a.line(site) > b.line(site)

        fun tagOf(all: Map<String, SiteWay>): String {
            val text = StringBuilder()
            for ((s, w) in all.toSortedMap()) text.append(w.line(s))
            return Crypto.sha256(Crypto.utf8(text.toString())).copyOf(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        /** The two lists of 0.14 as one: sites that moved to the computer's browser, and what was chosen for pages with a film. */
        fun ofOld(computer: Set<String>, films: Map<String, BrowserWay>): String {
            val arr = JSONArray()
            for (s in (computer + films.keys).filter { valid(it) }.sorted())
                arr.put(SiteWay(BrowserWay.LIVE.takeIf { s in computer }, false, films[s], 1).json(s))
            return arr.toString()
        }
    }
}

/** How a page opens. The user's choice for its site comes first, then Google's sites of an account, then the shared list. */
class SiteRules(private val mine: SiteWays, private val shared: () -> Map<String, BrowserWay>, private val general: () -> BrowserWay) {
    /** The way of this page's site; null: as every page. */
    fun way(url: String): BrowserWay? {
        val site = WebAddress.siteOf(url)
        if (site.isEmpty()) return null
        val chosen = mine.of(site)?.way
        if (chosen != null && chosen != BrowserWay.AUTO) return chosen
        if (WebAddress.isGoogleAccount(url)) return BrowserWay.LIVE
        // Whoever chose one way for all pages doesn't want a list of others to change that.
        return if (chosen == null && general() == BrowserWay.AUTO) shared()[site] else null
    }

    /** It was the user who chose it, as a rule. */
    fun isOwn(url: String) = mine.of(WebAddress.siteOf(url))?.let { it.own && it.way != null } == true

    /** In the phone's own browser. [url] null: the first page. */
    fun fast(url: String?, wifi: Boolean, broken: Boolean): Boolean = when (url?.let { way(it) }) {
        BrowserWay.FAST -> !broken
        BrowserWay.LIVE, BrowserWay.PICTURE -> false
        else -> general().opensFast(wifi, broken)
    }

    /** The user, or the list, wants it in the computer's browser. */
    fun there(url: String) = way(url).let { it == BrowserWay.LIVE || it == BrowserWay.PICTURE }

    /** As a picture, once it is in the computer's browser. A site that only moved there is seen as all others are. */
    fun picture(url: String): Boolean {
        val w = way(url)
        return w == BrowserWay.PICTURE || general() == BrowserWay.PICTURE && !(w == BrowserWay.LIVE && isOwn(url))
    }
}
