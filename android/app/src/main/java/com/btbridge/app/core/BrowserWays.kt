package com.btbridge.app.core

import org.json.JSONObject

/** How the pages of the browser get to this phone. */
enum class BrowserWay(val id: String) {
    /** The fast one over Wi-Fi, and the live copy over Bluetooth, which brings less of each page. */
    AUTO("auto"),
    /** The computer's separate browser, and this phone draws a copy of the page. A phone or a computer that can't: pictures. */
    LIVE("live"),
    /** The same browser, always as pictures. */
    PICTURE("picture"),
    /** Another browser, in this phone, with the computer's internet. The sign-ins of the first one aren't in it. */
    FAST("fast");

    /** Whether pages open in the phone's own browser. [broken]: it doesn't know who signs the computer's internet. */
    fun opensFast(wifi: Boolean, broken: Boolean) = this == FAST || this == AUTO && wifi && !broken

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** What there is a lot of on the screen, and a copy can't show. */
enum class Missing { VIDEO, DRAWING }

/** What the computer says about the shown tab ("live" in screen-info, PROTOCOL.md section 7). */
data class CopyState(val on: Boolean = false, val why: String = "", val video: Double = 0.0, val canvas: Double = 0.0) {
    /** Worth offering another way. A drawing is also in the copy, as it was when the page came: only a large one matters. */
    val missing: Missing? get() = when {
        !on -> null
        video >= .1 -> Missing.VIDEO
        canvas >= .3 -> Missing.DRAWING
        else -> null
    }
    /** It isn't the page itself that forces pictures. */
    val possible: Boolean get() = why.isEmpty()

    companion object {
        fun of(o: JSONObject) = CopyState(o.optBoolean("on"), o.optString("why"), o.optDouble("video", 0.0), o.optDouble("canvas", 0.0))
    }
}

/**
 * A tab of the browser. [child]: a link of another tab opened it. [fast]: of the phone's own browser, and not of the computer's;
 * then [beside] is the computer's tab from which it was opened.
 */
data class BrowserTab(val id: String, val title: String, val url: String, val active: Boolean, val child: Boolean = false,
    val fast: Boolean = false, val beside: String? = null) {
    /** The page, whatever part of it is shown. */
    val address: String get() = url.substringBefore('#')

    companion object {
        /** The computer doesn't open more tabs than this, and neither does the phone. */
        const val MOST = 12

        /** One list of both browsers: a tab of the phone's stands after the one it was opened from. Only the one that is seen is active. */
        fun join(computer: List<BrowserTab>, phone: List<BrowserTab>, phoneShown: Boolean): List<BrowserTab> =
            (computer.flatMap { c -> listOf(c) + phone.filter { it.beside == c.id } } + phone.filter { p -> computer.none { it.id == p.beside } })
                .map { if (it.active && it.fast != phoneShown) it.copy(active = false) else it }
    }
}
