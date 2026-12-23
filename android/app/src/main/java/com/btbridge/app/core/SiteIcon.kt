package com.btbridge.app.core

import org.json.JSONObject
import java.net.URL

/** A picture that a site has for itself. [size]: how wide it says it is; 0 when it doesn't say. */
data class IconLink(val url: String, val size: Int)

/** Where the picture of a site is, by what its page says. Nothing is asked here from anyone. */
object SiteIcon {
    /** Large enough for the home screen as it is. */
    const val GOOD = 144
    /** Smaller than this looks bad when it is enlarged. */
    const val SMALL = 48

    private val tag = Regex("<link\\b(?:[^<>\"']++|\"[^\"]*\"|'[^']*')*+>", RegexOption.IGNORE_CASE)
    private val attribute = Regex("([a-zA-Z-]+)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s\"'>]+)")

    /** The attributes of every `link` in the page, with small names. */
    private fun linksOf(html: String): List<Map<String, String>> = tag.findAll(html).map { t ->
        attribute.findAll(t.value).associate { a ->
            a.groupValues[1].lowercase() to a.groupValues[2].trim('"', '\'').replace("&amp;", "&").trim()
        }
    }.toList()

    private fun kinds(link: Map<String, String>) = (link["rel"] ?: "").lowercase().split(Regex("\\s+"))

    /** The pictures that the page at [page] names, the best one first. */
    fun links(html: String, page: String): List<IconLink> = order(linksOf(html).mapNotNull { l ->
        val kinds = kinds(l)
        val touch = kinds.any { it.startsWith("apple-touch-icon") }
        if (!touch && "icon" !in kinds) null
        else link(page, l["href"], l["type"], l["sizes"], if (touch) 180 else 0)
    })

    /** The address of the file where a site describes itself as an app, if it has one. */
    fun manifest(html: String, page: String): String? =
        linksOf(html).firstOrNull { "manifest" in kinds(it) }?.get("href")?.let { full(page, it) }?.takeIf { BrowserPages.isWeb(it) }

    /** The pictures in that file, which is at [at]. */
    fun ofManifest(json: String, at: String): List<IconLink> {
        val icons = runCatching { JSONObject(json.removePrefix("\uFEFF")).optJSONArray("icons") }.getOrNull() ?: return emptyList()
        return order((0 until icons.length()).mapNotNull { i ->
            val o = icons.optJSONObject(i) ?: return@mapNotNull null
            // One color only, for the system to paint.
            if (o.optString("purpose").trim() == "monochrome") null
            else link(at, o.optString("src"), o.optString("type"), o.optString("sizes"), 0)
        })
    }

    /** Where sites keep a picture without saying so. */
    fun usual(page: String): List<IconLink> =
        listOf(IconLink("/apple-touch-icon.png", 180), IconLink("/favicon.ico", 0)).mapNotNull { l -> full(page, l.url)?.let { l.copy(url = it) } }

    /** The smallest one that is good enough (it has to pass over Bluetooth), then the larger ones, and then from large to small. */
    fun order(list: List<IconLink>): List<IconLink> =
        list.distinctBy { it.url }.sortedBy { if (it.size >= GOOD) it.size else 1_000_000 - it.size }

    /** Null: not something that Android can draw. */
    private fun link(page: String, href: String?, type: String?, sizes: String?, usual: Int): IconLink? {
        if (href.isNullOrEmpty()) return null
        val url = (if (href.startsWith("data:", true)) href else full(page, href)) ?: return null
        if (type?.contains("svg", true) == true || url.startsWith("data:image/svg", true) || url.substringBefore('?').substringBefore('#').endsWith(".svg", true)) return null
        val size = Regex("(\\d+)[xX]\\d+").findAll(sizes ?: "").mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()
        return IconLink(url, size ?: usual)
    }

    private fun full(page: String, href: String): String? =
        runCatching { URL(URL(page), href).toString() }.getOrNull()?.takeIf { BrowserPages.isWeb(it) }

    /** For a site without a picture: the first letter or digit of its name. */
    fun letter(name: String, url: String): String {
        val from = (name + BrowserPages.site(url))
        val at = from.indexOfFirst { it.isLetterOrDigit() }
        return if (at < 0) "?" else from[at].uppercase()
    }

    /** The name to begin with: the page's own, not longer than fits under an icon with some room to spare. */
    fun name(title: String, url: String): String {
        val t = title.replace(Regex("\\s+"), " ").trim()
        return if (t.isEmpty()) BrowserPages.site(url) else if (t.length <= NAME) t else t.take(NAME).substringBeforeLast(' ').trimEnd(' ', '-', '|', ',', ':')
    }

    private const val NAME = 40
}
