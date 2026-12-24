package com.btbridge.mail;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.UUID;

/** הכפתורים של ההתראה, ותשובה מתוכה (גם מהמחשב). */
public final class ActionReceiver extends BroadcastReceiver {
    static final String REPLY = "reply", DISMISS = "dismiss";

    @Override
    public void onReceive(Context c, Intent i) {
        String key = i.getStringExtra("key"), what = i.getAction();
        if (key == null || what == null) return;
        if (what.equals(REPLY)) {
            Bundle b = Build.VERSION.SDK_INT >= 20 ? RemoteInput.getResultsFromIntent(i) : null;
            CharSequence t = b == null ? null : b.getCharSequence(REPLY);
            if (t != null && t.toString().trim().length() > 0) reply(c, key, t.toString().trim());
            return;
        }
        if (what.equals(DISMISS)) { Notifier.forget(key); return; }
        Store st = Store.get(c);
        String[] k = key.split("\n");
        Store.Account a = st.account(k[0]);
        JSONObject row = st.row(a, k[1]);
        if (row != null) st.act(a, what, "", Collections.singletonList(row), null);
        Notifier.cancel(c, key);
    }

    /** תשובה קצרה לשולח ההודעה האחרונה בשיחה. */
    static void reply(Context c, String key, String text) {
        Store st = Store.get(c);
        String[] k = key.split("\n");
        Store.Account a = st.account(k[0]);
        JSONObject row = st.row(a, k.length > 1 ? k[1] : "");
        if (row == null) return;
        JSONArray m = row.optJSONArray("m");
        JSONObject last = null;
        for (int i = 0; i < m.length(); i++) if (!m.optJSONObject(i).optString("f").equalsIgnoreCase(a.key) && !Store.hasLabel(m.optJSONObject(i), "^r")) last = m.optJSONObject(i);
        if (last == null) return;
        String s = row.optString("s");
        boolean ready = MailLink.ready(a.key), held = !ready && !Prefs.autoSend(c);
        if (!ready) MailLink.toast(c, held ? "אין חיבור למחשב. התשובה מחכה ב\"דואר יוצא\", ולא תישלח לבד" : "התשובה " + MailLink.when());
        try {
            JSONObject full = st.message(last.optString("id"));
            st.outAdd(new JSONObject().put("t", "send").put("key", UUID.randomUUID().toString()).put("acc", a.key).put("kind", "reply").put("state", held ? "held" : "wait").put("at", System.currentTimeMillis())
                    .put("to", new JSONArray().put(new JSONArray().put(last.optString("f")).put(last.optString("n")))).put("s", s.matches("(?i)re:.*") ? s : "Re: " + s)
                    .put("h", "<div dir=\"auto\">" + Ui.html(text).replace("\n", "<br>") + "</div>").put("th", row.optString("th")).put("re", last.optString("id"))
                    .put("smtp", full == null ? "" : full.optString("smtp")));
        } catch (JSONException ignored) { }
        st.act(a, "read", "", Collections.singletonList(row), null);
        Notifier.cancel(c, key);
        MailLink.flush();
    }
}
