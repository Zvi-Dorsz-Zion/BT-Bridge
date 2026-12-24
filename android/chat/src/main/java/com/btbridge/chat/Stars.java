package com.btbridge.chat;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.btbridge.chat.Model.Msg;

/**
 * הודעות שסומנו בכוכב. הסימון נשמר בטלפון בלבד: לבקשה של גוגל צ'אט לסימון בכוכב לא מצאנו תיעוד.
 * נשמר עותק קטן של ההודעה, כדי שהיא תישאר ברשימה גם אחרי שהיא יוצאת מההודעות השמורות.
 */
final class Stars {
    private Stars() { }

    private static Set<String> ids;

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("stars", Context.MODE_PRIVATE); }

    private static JSONArray read(Context c) {
        try { return new JSONArray(sp(c).getString("all", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static synchronized boolean has(Context c, String id) {
        if (ids == null) {
            ids = new HashSet<>();
            JSONArray a = read(c);
            for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i) != null) ids.add(a.optJSONObject(i).optString("id"));
        }
        return ids.contains(id);
    }

    static synchronized void set(Context c, Msg m, boolean on) {
        has(c, m.id);
        JSONArray a = read(c), out = new JSONArray();
        try {
            // החדש ראשון
            if (on) out.put(new JSONObject().put("g", m.gid).put("id", m.id).put("th", m.th).put("in", m.in).put("s", m.s).put("me", m.me).put("time", m.time).put("text", m.preview()));
        } catch (Exception ignored) { }
        for (int i = 0; i < a.length() && out.length() < 500; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optString("id").equals(m.id)) out.put(o);
        }
        if (on) ids.add(m.id); else ids.remove(m.id);
        sp(c).edit().putString("all", out.toString()).apply();
    }

    static List<Msg> list(Context c, String acc) {
        List<Msg> l = new ArrayList<>();
        JSONArray a = read(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && (acc.length() == 0 || o.optString("g").startsWith(acc + "|"))) l.add(Msg.from(o));
        }
        return l;
    }
}
