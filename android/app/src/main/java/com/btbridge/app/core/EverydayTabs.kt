package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/** A tab that is open in the computer's everyday browser. [active]: it is the one that is seen in its window. */
class EverydayTab(val id: Int, val title: String, val url: String, val active: Boolean)

/** One browser on the computer that has the extension of this program in it. */
class EverydayBrowser(val id: String, val name: String, val tabs: List<EverydayTab>)

/** "pc-tabs" (PROTOCOL.md section 7, "pc"). [ready]: the extension was prepared on the computer, also when no browser has it open now. */
class EverydayTabs(val browsers: List<EverydayBrowser>, val ready: Boolean) {
    companion object {
        /** Blocking. */
        fun of(s: Session) = of(s.request(JSONObject().put("op", "pc-tabs")))

        fun of(o: JSONObject) = EverydayTabs(objects(o.optJSONArray("items")).map { b ->
            EverydayBrowser(b.optString("id"), b.optString("name"), objects(b.optJSONArray("tabs")).map { t ->
                EverydayTab(t.optInt("tab"), t.optString("title"), t.optString("url"), t.optBoolean("active"))
            })
        }, o.optBoolean("ready"))

        private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
}
