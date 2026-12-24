package com.btbridge.chat;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;
import com.btbridge.chat.Model.User;

/**
 * בחירת צ'אט: להעביר אליו הודעה, או לשתף אליו מאפליקציה אחרת. התוכן נכנס לשורת הכתיבה, ונשלח רק כשלוחצים שם על שליחה.
 * וגם "צ'אט חדש": בחירת אדם, או כתובת מייל.
 */
public final class PickActivity extends ListScreen {
    private boolean fresh, busy;
    private String acc;

    static void newChat(Activity a) {
        a.startActivity(new Intent(a, PickActivity.class).putExtra("new", true));
        a.overridePendingTransition(R.anim.in_left, R.anim.stay);
    }

    /** העברת הודעה: הטקסט והעיצוב, והתמונה או הקובץ אם הם כבר בטלפון. */
    static void forward(Activity a, Msg m) {
        Intent i = new Intent(a, PickActivity.class).putExtra("text", m.text).putExtra("fmt", m.f == null ? "" : m.f.toString());
        java.io.File f = null;
        String name = "", ct = "";
        if (m.images() > 0 && !m.isVideo(0)) { f = Pics.imageFile(a, m.id, 0); name = "image.jpg"; ct = "image/jpeg"; }
        else if (m.files() > 0) { f = FileCard.file(a, m, 0); name = f.getName(); ct = m.fs.optJSONObject(0).optString("ct"); }
        if (f != null && f.exists()) i.putExtra("file", f.getPath()).putExtra("name", name).putExtra("ct", ct);
        else if (m.text.length() == 0) { Toast.makeText(a, "קודם צריך להוריד את הקובץ לטלפון", Toast.LENGTH_LONG).show(); return; }
        if (m.images() + m.files() > 1) Toast.makeText(a, "מועבר רק הקובץ הראשון", Toast.LENGTH_LONG).show();
        a.startActivity(i);
        a.overridePendingTransition(R.anim.in_left, R.anim.stay);
    }

    @Override
    protected void onCreate(Bundle b) {
        fresh = getIntent().getBooleanExtra("new", false);
        acc = Store.current(this);
        super.onCreate(b);
    }

    @Override protected String hint() { return fresh ? "שם או כתובת מייל" : "חיפוש צ'אט"; }
    @Override protected String title() { return fresh ? "צ'אט חדש" : "שליחה אל"; }
    @Override protected String emptyText() { return fresh ? "אפשר לכתוב כתובת מייל מלאה.\nמי שעוד לא התכתב איתך יצטרך לאשר את ההודעה הראשונה." : "לא נמצאו צ'אטים"; }

    @Override
    protected void fill(String query) {
        Store st = Store.get(this);
        String q = query.toLowerCase(Locale.ROOT);
        if (!fresh) {
            for (Chat c : st.chatList(acc)) {
                String t = st.title(c);
                if (c.blocked || q.length() > 0 && !t.toLowerCase(Locale.ROOT).contains(q)) continue;
                Line l = new Line();
                l.name = t;
                l.avatar = st.chatAvatar(c);
                l.group = !c.dm;
                l.emoji = c.dm ? "" : c.em;
                l.open = () -> to(c.gid);
                lines.add(l);
            }
            return;
        }
        if (q.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            Line l = new Line();
            l.name = query;
            l.text = "התחלת צ'אט עם הכתובת הזו";
            l.open = () -> start("", query);
            lines.add(l);
        }
        List<User> all = st.people();
        Collections.sort(all, (x, y) -> x.name.compareToIgnoreCase(y.name));
        for (User u : all) {
            if (u.name.length() == 0 || u.id.equals(acc) || !MentionBox.matches(u.name, q) && !u.mail.toLowerCase(Locale.ROOT).startsWith(q)) continue;
            Line l = new Line();
            l.name = u.name;
            l.avatar = u.av;
            l.text = u.mail;
            l.open = () -> start(u.id, u.mail);
            lines.add(l);
        }
    }

    /** הצ'אט שכבר יש עם האדם הזה, או חדש. */
    private void start(String user, String mail) {
        Store st = Store.get(this);
        for (Chat c : st.chatList(acc)) if (user.length() > 0 && c.dm && c.users.length == 1 && c.users[0].equals(user)) { go(new Intent(this, ChatActivity.class).putExtra("g", c.gid)); return; }
        if (busy) return;
        if (mail.length() == 0) { Toast.makeText(this, "לאדם הזה אין כאן כתובת מייל. אפשר לכתוב אותה למעלה", Toast.LENGTH_LONG).show(); return; }
        String err = ChatLink.ask("newdm", acc + "|", o -> {
            busy = false;
            if (isFinishing()) return;
            if (o.optString("g").length() > 0) go(new Intent(this, ChatActivity.class).putExtra("g", o.optString("g")));
            else Toast.makeText(this, "הצ'אט לא נפתח: " + o.optString("err"), Toast.LENGTH_LONG).show();
        }, "mail", mail);
        busy = err == null;
        Toast.makeText(this, err == null ? "פותח צ'אט…" : err, Toast.LENGTH_SHORT).show();
    }

    private void to(String gid) {
        Intent in = getIntent(), out = new Intent(this, ChatActivity.class).putExtra("g", gid);
        // מאפליקציה אחרת נכנסים דרך הכינוי Share בלבד, ומשם לא מקבלים נתיב של קובץ: הוא יכול להיות קובץ פרטי שלנו
        boolean outside = in.getComponent() != null && in.getComponent().getClassName().endsWith(".Share");
        if (!outside) {
            for (String k : new String[]{"text", "fmt", "file", "name", "ct"}) if (in.getStringExtra(k) != null) out.putExtra(k, in.getStringExtra(k));
            go(out);
            return;
        }
        // שיתוף מאפליקציה אחרת
        CharSequence t = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (t != null) out.putExtra("text", t.toString());
        Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u == null) { go(out); return; }
        if (busy) return;
        busy = true;
        Toast.makeText(this, "מכין את הקובץ…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String[] got = Outbox.copy(this, u);
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing()) return;
                if (got[0] == null) { Toast.makeText(this, got[1], Toast.LENGTH_LONG).show(); return; }
                go(out.putExtra("file", got[0]).putExtra("name", got[1]).putExtra("ct", got[2]));
            });
        }, "share-in").start();
    }

    private void go(Intent i) {
        startActivity(i);
        super.finish();
        overridePendingTransition(R.anim.in_left, R.anim.stay);
    }
}
