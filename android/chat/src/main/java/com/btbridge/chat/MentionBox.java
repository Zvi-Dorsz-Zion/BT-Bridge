package com.btbridge.chat;

import android.app.Activity;
import android.text.Editable;
import android.text.Spanned;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;

/** כשכותבים @ בצ'אט של כמה אנשים: שמות לבחירה מעל שורת הכתיבה. */
final class MentionBox extends LinearLayout {
    private static final int SHOW = 4;
    private final Activity a;
    private final EditText input;
    private final String gid;
    private List<String> people;      // מי שאפשר להזכיר, מי שכתב לאחרונה קודם
    private boolean asked;

    MentionBox(Activity a, EditText input, String gid) {
        super(a);
        this.a = a;
        this.input = input;
        this.gid = gid;
        setOrientation(VERTICAL);
        Th.rtl(this);
        setBackgroundColor(Th.SURFACE);
        setVisibility(GONE);
    }

    /** תחילת ה-@ שהסמן נמצא אחריו, או 1-. */
    private static int start(CharSequence t, int cursor) {
        for (int i = cursor - 1; i >= 0 && cursor - i <= 30; i--) {
            char c = t.charAt(i);
            if (c == '\n') return -1;
            if (c == '@') return i == 0 || Character.isWhitespace(t.charAt(i - 1)) ? i : -1;
        }
        return -1;
    }

    void update() {
        Chat c = Store.get(a).chat(gid);
        Editable e = input.getText();
        int cur = input.getSelectionStart(), at = c == null || c.dm && c.users.length < 2 || cur != input.getSelectionEnd() || cur < 0 ? -1 : start(e, cur);
        // בתוך אזכור שכבר נבחר לא מציעים שוב
        if (at < 0 || e.getSpans(at, at + 1, Rich.At.class).length > 0) { setVisibility(GONE); return; }
        if (people == null) collect(c);
        String q = e.subSequence(at + 1, cur).toString().toLowerCase(Locale.ROOT);
        removeAllViews();
        Store st = Store.get(a);
        for (String id : people) {
            String n = st.userName(id);
            if (n.length() == 0 || !matches(n, q)) continue;
            addView(row(id, n, at));
            if (getChildCount() == SHOW) break;
        }
        setVisibility(getChildCount() > 0 ? VISIBLE : GONE);
    }

    static boolean matches(String name, String q) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith(q) || n.contains(" " + q);
    }

    private void collect(Chat c) {
        Set<String> all = new LinkedHashSet<>();
        List<Msg> l = Store.get(a).snapshot(gid);
        for (int i = l.size() - 1; i >= 0; i--) if (!l.get(i).me && l.get(i).s.length() > 0) all.add(l.get(i).s);
        for (String u : c.users) all.add(u);
        all.remove(c.acc());
        people = new ArrayList<>(all);
        if (asked) return;
        asked = true;
        // במרחב יש גם מי שעוד לא כתב
        ChatLink.ask("members", gid, o -> {
            JSONArray u = o.optJSONArray("u");
            if (u == null || people == null) return;
            Set<String> more = new LinkedHashSet<>(people);
            for (int i = 0; i < u.length(); i++) if (!u.optString(i).equals(c.acc())) more.add(u.optString(i));
            people = new ArrayList<>(more);
            if (!a.isFinishing()) update();
        });
    }

    private View row(String id, String name, int at) {
        LinearLayout r = Th.row(a);
        r.setPadding(Th.dp(a, 16), 0, Th.dp(a, 16), 0);
        r.setMinimumHeight(Th.dp(a, 44));
        r.setBackgroundDrawable(Th.ripple(0));
        AvatarView av = new AvatarView(a);
        av.set(name, Store.get(a).userAvatar(id), false);
        r.addView(av, Th.lp(Th.dp(a, 28), Th.dp(a, 28)));
        TextView t = Th.text(a, name, 15, Th.TEXT, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(Th.dp(a, 12), 0, Th.dp(a, 12), 0);
        r.addView(t, Th.lp(0, -2, 1));
        r.setOnClickListener(v -> {
            Editable e = input.getText();
            int cur = Math.max(at, Math.min(e.length(), input.getSelectionStart()));
            e.replace(at, cur, "@" + name + " ");
            e.setSpan(new Rich.At(id), at, at + 1 + name.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            input.setSelection(Math.min(e.length(), at + name.length() + 2));
            setVisibility(GONE);
        });
        return r;
    }
}
