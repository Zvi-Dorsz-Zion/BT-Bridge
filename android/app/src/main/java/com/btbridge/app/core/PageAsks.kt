package com.btbridge.app.core

import org.json.JSONObject
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

// What a page asks of the user, and the phone answers in its place (PROTOCOL.md section 7: "file" and "date" in "screen-info").

/**
 * The page asks for files. [accept]: which kinds, as the page wrote it. [folder]: it wants a whole folder, which can't be given from
 * here. [to]: the folder on the computer where files of the phone go first.
 */
class FileAsk(val id: Int, val many: Boolean, val accept: String, val folder: Boolean, val to: String) {
    /** For the system's picker. One kind that isn't known opens it for every file: better too many than not the one that is needed. */
    fun mimes(ofExtension: (String) -> String?): Array<String> {
        val all = accept.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
            .map { if (it.startsWith(".")) ofExtension(it.drop(1)) else it.takeIf { m -> '/' in m } }
        return if (all.isEmpty() || null in all) arrayOf("*/*") else all.filterNotNull().distinct().toTypedArray()
    }

    companion object {
        fun of(o: JSONObject) = FileAsk(o.optInt("id"), o.optBoolean("many"), o.optString("accept"), o.optBoolean("dir"), o.optString("to"))

        /** A name that Windows takes. */
        fun plainName(name: String): String =
            name.map { if (it < ' ' || it in "\\/:*?\"<>|") '_' else it }.joinToString("").trim().trimEnd('.', ' ').ifEmpty { "קובץ" }
    }
}

/** A day and a time of day. [month] is from 1. */
data class PageDate(val year: Int, val month: Int, val day: Int, val hour: Int = 0, val minute: Int = 0) {
    /** As the page's field writes it. */
    fun text(kind: String): String = when (kind) {
        "date" -> "%04d-%02d-%02d".format(Locale.ROOT, year, month, day)
        "time" -> "%02d:%02d".format(Locale.ROOT, hour, minute)
        "month" -> "%04d-%02d".format(Locale.ROOT, year, month)
        "week" -> {
            // Weeks are counted from Monday, and belong to the year of their Thursday.
            val c = calendar(year, month, day)
            c.add(Calendar.DAY_OF_MONTH, 3 - (c.get(Calendar.DAY_OF_WEEK) + 5) % 7)
            "%04d-W%02d".format(Locale.ROOT, c.get(Calendar.YEAR), (c.get(Calendar.DAY_OF_YEAR) - 1) / 7 + 1)
        }
        else -> text("date") + "T" + text("time")
    }

    companion object {
        private fun calendar(y: Int, m: Int, d: Int) = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, m - 1, d) }

        private val day = Regex("(\\d{4,6})-(\\d\\d)-(\\d\\d)(?:[T ](\\d\\d):(\\d\\d).*)?")
        private val time = Regex("(\\d\\d):(\\d\\d).*")
        private val month = Regex("(\\d{4,6})-(\\d\\d)")
        private val week = Regex("(\\d{4,6})-W(\\d\\d)")

        /** What the field says, or null when it is empty. What the kind doesn't have comes from [now]. */
        fun of(kind: String, value: String, now: PageDate): PageDate? {
            fun n(m: MatchResult, i: Int) = m.groupValues[i].toIntOrNull() ?: 0
            return when (kind) {
                "time" -> time.matchEntire(value)?.let { now.copy(hour = n(it, 1), minute = n(it, 2)) }
                "month" -> month.matchEntire(value)?.let { PageDate(n(it, 1), n(it, 2), 1) }
                "week" -> week.matchEntire(value)?.let {
                    // January 4th is always in the first week.
                    val c = calendar(n(it, 1), 1, 4)
                    c.add(Calendar.DAY_OF_MONTH, (n(it, 2) - 1) * 7 - (c.get(Calendar.DAY_OF_WEEK) + 5) % 7)
                    PageDate(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
                }
                else -> day.matchEntire(value)?.let { m ->
                    if (m.groupValues[4].isEmpty()) PageDate(n(m, 1), n(m, 2), n(m, 3), now.hour, now.minute)
                    else PageDate(n(m, 1), n(m, 2), n(m, 3), n(m, 4), n(m, 5))
                }
            }?.takeIf { it.month in 1..12 && it.day in 1..31 && it.hour in 0..23 && it.minute in 0..59 }
        }
    }
}

/** A field for a date or a time was tapped. [kind]: "date", "time", "datetime-local", "month" or "week". [need]: it can't stay empty. */
class DateAsk(val kind: String, val value: String, val min: String, val max: String, val need: Boolean) {
    companion object {
        fun of(o: JSONObject) = DateAsk(o.optString("k"), o.optString("v"), o.optString("min"), o.optString("max"), o.optBoolean("need"))
    }
}
