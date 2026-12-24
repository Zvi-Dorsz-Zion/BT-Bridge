package com.btbridge.chat;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;

import java.util.List;
import java.util.Locale;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;

/** הודעות מתוך מה ששמור בטלפון: חיפוש, אזכורים שלי, הודעות בכוכב, או הקבצים והתמונות של צ'אט. */
public final class FindActivity extends ListScreen {
    static final String TEXT = "text", MENTIONS = "mentions", STARS = "stars", FILES = "files";
    private String what, gid, acc;

    /** gid ריק = בכל הצ'אטים של החשבון. */
    static void open(Activity a, String what, String gid, String query) {
        a.startActivity(new Intent(a, FindActivity.class).putExtra("what", what).putExtra("g", gid).putExtra("q", query));
        a.overridePendingTransition(R.anim.in_left, R.anim.stay);
    }

    @Override
    protected void onCreate(Bundle b) {
        what = getIntent().getStringExtra("what");
        gid = getIntent().getStringExtra("g");
        if (what == null) what = TEXT;
        if (gid == null) gid = "";
        acc = Store.current(this);
        super.onCreate(b);
        String q = getIntent().getStringExtra("q");
        if (search != null && b == null && q != null) { search.setText(q); search.setSelection(search.length()); }
    }

    @Override protected String hint() { return what.equals(TEXT) ? "חיפוש בהודעות" : null; }

    @Override
    protected String title() {
        if (what.equals(MENTIONS)) return "אזכורים שלי";
        if (what.equals(STARS)) return "הודעות בכוכב";
        Chat c = gid.length() > 0 ? Store.get(this).chat(gid) : null;
        String in = c == null ? "" : Store.get(this).title(c);
        if (what.equals(FILES)) return "קבצים ותמונות" + (in.length() > 0 ? ": " + in : "");
        return in.length() > 0 ? in : "בכל הצ'אטים";
    }

    @Override
    protected String emptyText() {
        if (what.equals(MENTIONS)) return "כאן יופיעו הודעות שבהן הזכירו אותך עם @";
        if (what.equals(STARS)) return "כדי לסמן הודעה בכוכב: לחיצה ארוכה עליה בתוך הצ'אט.\nהסימון נשמר בטלפון הזה בלבד.";
        if (what.equals(FILES)) return "אין קבצים או תמונות בהודעות ששמורות בטלפון";
        return search.length() == 0 ? "החיפוש הוא בהודעות ששמורות בטלפון, וגם בלי חיבור למחשב.\nלהודעות ישנות יותר: פותחים את הצ'אט וגוללים למעלה." : "לא נמצאו הודעות";
    }

    @Override
    protected void fill(String query) {
        Store st = Store.get(this);
        List<Msg> found = what.equals(STARS) ? Stars.list(this, acc)
                : st.find(acc, gid, query, what.equals(MENTIONS) ? Store.FIND_MENTIONS : what.equals(FILES) ? Store.FIND_FILES : Store.FIND_TEXT);
        for (Msg m : found) {
            Chat c = st.chat(m.gid);
            String who = m.me ? "את/ה" : st.userName(m.s), in = c == null ? "" : st.title(c);
            Line l = new Line();
            l.name = who.length() == 0 ? in : gid.length() > 0 || in.length() == 0 || in.equals(who) ? who : who + " · " + in;
            l.avatar = st.userAvatar(m.s);
            l.time = Fmt.listTime(m.time);
            l.text = mark(m.preview(), query);
            l.open = () -> {
                startActivity(new Intent(this, ChatActivity.class).putExtra("g", m.gid).putExtra("at", m.id).putExtra("th", m.in && m.th.length() > 0 ? m.th : null));
                overridePendingTransition(R.anim.in_left, R.anim.stay);
            };
            lines.add(l);
        }
    }

    /** מדגיש את מה שחיפשו, ומתחיל קצת לפניו כשהוא רחוק. */
    private static CharSequence mark(String text, String q) {
        if (q.length() == 0) return text;
        int at = text.toLowerCase(Locale.ROOT).indexOf(q.toLowerCase(Locale.ROOT));
        if (at < 0) return text;
        if (at > 50) { text = "…" + text.substring(at - 30); at = 31; }
        SpannableString s = new SpannableString(text);
        s.setSpan(new BackgroundColorSpan(Th.alpha(Th.PRIMARY, 0x33)), at, Math.min(text.length(), at + q.length()), 0);
        return s;
    }
}
