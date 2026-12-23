package com.btbridge.app.core

import java.net.URLDecoder
import java.net.URLEncoder

/** What the phone's own browser screen has to know about addresses. The first two are the same as in RemoteBrowser.cs. */
object WebAddress {
    const val HOME = "https://www.google.com"
    private val scheme = Regex("^(https?|about):", RegexOption.IGNORE_CASE)

    /** What was typed in the address bar: an address, or words to search. */
    fun of(typed: String): String {
        val t = typed.trim()
        return when {
            scheme.containsMatchIn(t) -> t
            ' ' !in t && '.' in t -> "https://$t"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
        }
    }

    /** The site's full name, as it is in the address. */
    fun host(url: String): String {
        if ("://" !in url) return ""
        val at = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        return (if (at.startsWith("[")) at.substring(1).substringBefore(']') else at.substringBefore(':')).lowercase()
    }

    /** The site, the same for its address for phones ("m.") and for computers. Empty when it isn't a web address. */
    fun siteOf(url: String): String {
        if (!BrowserPages.isWeb(url)) return ""
        val parts = host(url).split('.').toMutableList()
        for (i in parts.size - 3 downTo 0)
            if (parts[i] == "www" || (parts[i] == "m" || parts[i] == "mobile") && !(parts.size == 3 && parts[1].length <= 3 && parts[2].length == 2)) // m.co.il is a site
                parts.removeAt(i)
        return parts.joinToString(".")
    }

    /** Where people sign in to a Google account. Google refuses that on purpose in a browser that is part of an app. */
    fun isGoogleSignIn(url: String) = BrowserPages.isWeb(url) && host(url) == "accounts.google.com"

    private val google = setOf("mail", "chat", "drive", "docs", "sheets", "slides", "calendar", "contacts", "photos", "keep", "meet", "tasks",
        "myaccount", "classroom", "voice", "messages").map { "$it.google.com" }.toSet() + setOf("gmail.com", "www.gmail.com")

    /** Shows nothing without a Google account, so in a browser that is part of an app it only leads to a refusal. */
    fun isGoogleAccount(url: String) = BrowserPages.isWeb(url) && host(url) in google

    /** One choice for all of it would also catch every search, or a sign-in in the middle of another site. */
    fun isShared(site: String) = Regex("(accounts\\.)?google(\\.[a-z]{2,3}){1,2}").matches(site)

    /** The page that the sign-in goes on to, when its address says so. */
    fun afterSignIn(url: String): String? = url.substringBefore('#').substringAfter('?', "").split('&')
        .firstOrNull { it.startsWith("continue=") }?.let { runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrNull() }
        ?.takeIf { BrowserPages.isWeb(it) && !isGoogleSignIn(it) }

    /** The name for a file that a site sends: from its headers, or from the address. Safe to use as a file's name. */
    fun fileName(url: String, disposition: String?, mime: String?, extensionOf: (String) -> String?): String {
        val d = disposition ?: ""
        val named = Regex("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(d)
            ?.let { m -> runCatching { URLDecoder.decode(m.groupValues[2].trim().trim('"').replace("+", "%2B"), m.groupValues[1]) }.getOrNull() }
            ?: Regex("filename\\s*=\\s*(\"([^\"]*)\"|[^;]+)", RegexOption.IGNORE_CASE).find(d)
                ?.let { m -> m.groupValues[2].ifEmpty { m.groupValues[1] }.trim() }
            ?: runCatching { URLDecoder.decode(url.substringBefore('#').substringBefore('?').substringAfter("://").substringAfter('/', "").substringAfterLast('/').replace("+", "%2B"), "UTF-8") }.getOrNull()
        // Only the last part, without what a file's name can't have, and never hidden.
        var name = (named ?: "").substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' && it !in ":*?\"<>|" }.trim().trimStart('.').trimEnd('.', ' ')
        if (name.length > 120) name = name.take(100) + name.takeLast(20).let { if ('.' in it) "." + it.substringAfterLast('.') else "" }
        if (name.isEmpty()) name = "קובץ"
        val kind = mime?.substringBefore(';')?.trim().orEmpty()
        if ('.' !in name && kind.isNotEmpty() && kind != "application/octet-stream") extensionOf(kind)?.let { name += ".$it" }
        return name
    }
}
