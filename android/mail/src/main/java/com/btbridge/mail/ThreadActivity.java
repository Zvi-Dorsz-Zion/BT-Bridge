package com.btbridge.mail;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** שיחה שלמה, במראה של ג'ימייל: הנושא, כרטיס לכל הודעה, וכפתורי התשובה למטה. */
public final class ThreadActivity extends Screen implements Store.Listener, MailLink.Listener {
    /** השיחה שעל המסך: עליה לא מתריעים. */
    static volatile String visible = "";

    private Store st;
    private Store.Account acc;
    private String th;
    private Folder folder;
    private JSONObject row;
    private final Map<String, JSONObject> full = new HashMap<>();
    private final Set<String> open = new HashSet<>(), quotes = new HashSet<>(), pictures = new HashSet<>();
    private boolean loading, unfolded, seen;
    private String failed, drawn = "";
    private ScrollView scroll;
    private LinearLayout page, bar;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.window(this, Ui.BG);
        st = Store.get(this);
        acc = st.account(String.valueOf(getIntent().getStringExtra("acc")));
        th = String.valueOf(getIntent().getStringExtra("th"));
        row = st.row(acc, th);
        if (row == null) { finish(); return; }
        String q = getIntent().getStringExtra("q");
        folder = Folder.of(q == null ? "@primary" : q, acc.labels);

        LinearLayout root = Ui.col(this);
        bar = Ui.row(this);
        root.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, Ui.narrow(this) ? 46 : 56)));
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        page = Ui.col(this);
        page.setPaddingRelative(0, 0, 0, Ui.dp(this, 24));
        scroll.addView(page, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        root.addView(scroll, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        Ui.insets(root);
        setContentView(root);

        // פתוחות: מה שלא נקרא, והאחרונה
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; i < m.length(); i++) if (st.unreadMsg(m.optJSONObject(i)) || i == m.length() - 1) open.add(m.optJSONObject(i).optString("id"));
        bar();
        draw();
        get();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (row == null) return;
        visible = th;
        st.listen(this, true);
        MailLink.listen(this, true);
        Notifier.cancel(this, acc.key + "\n" + th);
        onMailChanged();
    }

    @Override
    protected void onStop() {
        super.onStop();
        visible = "";
        st.listen(this, false);
        MailLink.listen(this, false);
    }

    @Override protected void onDestroy() { super.onDestroy(); kill(page); }

    /** רכיבי הדפדפן לא מתפנים לבד. */
    private static void kill(View v) {
        if (v instanceof BodyView) { ((BodyView) v).destroy(); return; }
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) kill(((android.view.ViewGroup) v).getChildAt(i));
    }

    @Override
    public void onMailChanged() {
        JSONObject r = st.row(acc, th);
        if (r == null) return;
        boolean grew = Store.ids(r).size() > Store.ids(row).size();
        if (grew) { List<String> had = Store.ids(row); for (String id : Store.ids(r)) if (!had.contains(id)) open.add(id); }
        row = r;
        if (grew) get();
        bar();
        draw();
    }

    @Override public void onLinkChanged() { if (MailLink.ready() && failed != null) get(); }

    // ---------------------------------------------------------------- טעינה

    private void get() {
        JSONArray need = new JSONArray();
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; i < m.length(); i++) {
            String id = m.optJSONObject(i).optString("id");
            if (full.containsKey(id)) continue;
            // טיוטה משתנה, ולכן היא לא נשמרת
            JSONObject x = Store.hasLabel(m.optJSONObject(i), "^r") ? null : st.message(id);
            if (x != null) full.put(id, x); else need.put(id);
        }
        if (need.length() == 0) { done(); return; }
        if (loading) return;
        loading = true;
        failed = null;
        JSONObject o = new JSONObject();
        try { o.put("acc", acc.key).put("th", th).put("msgs", need); } catch (JSONException ignored) { }
        MailLink.ask("thread", o, (r, err) -> {
            loading = false;
            if (isFinishing()) return;
            if (r == null) { failed = err; draw(); return; }
            JSONArray l = r.optJSONArray("items");
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                full.put(x.optString("id"), x);
                boolean draft = false;
                JSONArray now = row.optJSONArray("m");
                for (int j = 0; j < now.length(); j++) if (now.optJSONObject(j).optString("id").equals(x.optString("id"))) draft = Store.hasLabel(now.optJSONObject(j), "^r");
                if (!draft) new Thread(() -> st.saveMessage(x)).start();
                for (String k : new String[]{"to", "cc"}) st.met(x.optJSONArray(k));
            }
            done();
        });
        draw();
    }

    private void done() {
        draw();
        // עכשיו היא באמת על המסך
        if (!seen || visible.equals(th)) { seen = true; st.opened(acc, row); }
    }

    // ---------------------------------------------------------------- סרגל

    private void bar() {
        bar.removeAllViews();
        bar.addView(Ui.flip(Ui.button(this, R.drawable.ic_arrow_back, Ui.TEXT, "חזרה", v -> finish())));
        bar.addView(new View(this), Ui.grow());
        boolean trash = Store.has(row, "^k"), spam = Store.has(row, "^s"), inbox = Store.has(row, "^i") && !trash && !spam;
        if (inbox) bar.addView(Ui.button(this, R.drawable.ic_archive, Ui.TEXT, "ארכיון", v -> act("archive")));
        else bar.addView(Ui.button(this, R.drawable.ic_move_to_inbox, Ui.TEXT, "העברה לדואר הנכנס", v -> act(spam ? "notspam" : "inbox")));
        if (!trash) bar.addView(Ui.button(this, R.drawable.ic_delete, Ui.TEXT, "מחיקה", v -> act("trash")));
        bar.addView(Ui.button(this, R.drawable.ic_mark_email_unread, Ui.TEXT, "סימון כלא נקרא", v -> act("unread")));
        bar.addView(Ui.button(this, R.drawable.ic_more_vert, Ui.TEXT, "עוד", v -> {
            PopupMenu m = new PopupMenu(this, v);
            if (!acc.labels.isEmpty()) m.getMenu().add(0, 1, 0, "שינוי תוויות");
            if (!spam) m.getMenu().add(0, 2, 0, "דיווח על ספאם");
            m.getMenu().add(0, 3, 0, "הגדרות");
            m.setOnMenuItemClickListener(i -> {
                if (i.getItemId() == 1) MainActivity.labels(this, st, acc, Collections.singletonList(row), null);
                else if (i.getItemId() == 2) act("spam");
                else startActivity(new Intent(this, SettingsActivity.class));
                return true;
            });
            m.show();
        }));
    }

    private void act(String what) {
        st.act(acc, what, "", Collections.singletonList(row), what.equals("unread") ? Store.ids(row).subList(Store.ids(row).size() - 1, Store.ids(row).size()) : null);
        String s = MainActivity.done(what, 1);
        if (s != null) android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
        finish();
    }

    // ---------------------------------------------------------------- הדף

    /** מצייר מחדש רק כשמשהו שרואים השתנה: דף של הודעה שנטען שוב מהבהב. */
    private void draw() {
        StringBuilder sig = new StringBuilder().append(row.optJSONArray("m")).append(full.keySet()).append(open).append(quotes).append(pictures).append(unfolded).append(loading).append(failed);
        // סימון כנקרא לא נראה במסך הזה
        String now = sig.toString().replace("\"^u\"", "").replace(",,", ",").replace("[,", "[").replace(",]", "]");
        if (now.equals(drawn)) return;
        drawn = now;
        int side = Ui.dp(this, Ui.narrow(this) ? 10 : 16);
        Map<String, BodyView> bodies = new HashMap<>();
        collect(page, bodies);
        page.removeAllViews();

        LinearLayout head = new LinearLayout(this);
        head.setPaddingRelative(side, Ui.dp(this, 6), side - Ui.dp(this, 8), Ui.dp(this, 8));
        LinearLayout words = Ui.col(this);
        TextView s = Ui.text(this, row.optString("s").isEmpty() ? "(ללא נושא)" : row.optString("s"), Ui.narrow(this) ? 18 : 22, Ui.TEXT, false);
        s.setLineSpacing(0, 1.12f);
        s.setTextIsSelectable(true);
        words.addView(s, Ui.lp(Ui.MATCH, Ui.WRAP));
        LinearLayout chips = Ui.row(this);
        if (Store.has(row, "^i")) chips.addView(Ui.chip(this, "דואר נכנס"), Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 6), 0));
        for (String[] l : acc.labels) if (Store.has(row, l[0]) && chips.getChildCount() < 4) chips.addView(Ui.chip(this, l[1]), Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 6), 0));
        words.addView(chips, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 8), 0, 0));
        head.addView(words, Ui.grow());
        boolean on = Store.has(row, "^t");
        ImageView star = Ui.button(this, on ? R.drawable.ic_star : R.drawable.ic_star_border, on ? Ui.STAR : Ui.SUB, on ? "הסרת הכוכב" : "סימון בכוכב", v -> {
            List<String> ids = Store.ids(row);
            st.act(acc, on ? "unstar" : "star", "", Collections.singletonList(row), on ? null : ids.subList(ids.size() - 1, ids.size()));
        });
        head.addView(star);
        page.addView(head, Ui.lp(Ui.MATCH, Ui.WRAP));

        JSONArray m = row.optJSONArray("m");
        List<JSONObject> shown = new ArrayList<>();
        // הודעות באשפה מוסתרות, אלא אם כל השיחה שם
        boolean trash = folder.label.equals("^k");
        for (int i = 0; i < m.length(); i++) if (trash || !Store.hasLabel(m.optJSONObject(i), "^k")) shown.add(m.optJSONObject(i));
        if (shown.isEmpty()) for (int i = 0; i < m.length(); i++) shown.add(m.optJSONObject(i));
        int n = shown.size(), hidden = 0;
        for (int i = 1; i < n - 2; i++) if (!open.contains(shown.get(i).optString("id"))) hidden++;
        boolean fold = !unfolded && hidden > 1, told = false;
        for (int i = 0; i < n; i++) {
            JSONObject x = shown.get(i);
            boolean is = open.contains(x.optString("id"));
            if (fold && i > 0 && i < n - 2 && !is) {
                if (!told) { page.addView(folded(hidden, side)); told = true; }
                continue;
            }
            page.addView(card(x, is, side, bodies), Ui.lp(Ui.MATCH, Ui.WRAP));
            if (i < n - 1) page.addView(Ui.line(this));
        }
        if (failed != null) {
            TextView t = Ui.text(this, failed + "\nהקש כדי לנסות שוב", 14, Ui.SUB, false);
            t.setGravity(Gravity.CENTER);
            t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            t.setPaddingRelative(side, Ui.dp(this, 20), side, Ui.dp(this, 20));
            t.setOnClickListener(v -> get());
            page.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP));
        }
        // רכיבים שלא חזרו למסך
        for (BodyView v : bodies.values()) if (v.getParent() == null) v.destroy();

        JSONObject last = null;
        for (JSONObject x : shown) if (!Store.hasLabel(x, "^r")) last = x;
        if (last != null && full.containsKey(last.optString("id"))) {
            JSONObject f = full.get(last.optString("id"));
            LinearLayout l = Ui.row(this);
            int gap = Ui.dp(this, Ui.narrow(this) ? 5 : 8);
            l.addView(Ui.pill(this, R.drawable.ic_reply, true, "השב", v -> write(f, "reply")), Ui.margins(Ui.grow(), 0, 0, gap, 0));
            if (others(f)) l.addView(Ui.pill(this, R.drawable.ic_reply_all, true, "השב לכולם", v -> write(f, "all")), Ui.margins(new LinearLayout.LayoutParams(0, Ui.WRAP, Ui.narrow(this) ? 1.35f : 1.5f), 0, 0, gap, 0));
            l.addView(Ui.pill(this, R.drawable.ic_forward, true, "העבר", v -> write(f, "forward")), Ui.grow());
            page.addView(l, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 20), side, 0));
        }
    }

    private static void collect(View v, Map<String, BodyView> to) {
        if (v instanceof BodyView) { to.put((String) v.getTag(), (BodyView) v); ((android.view.ViewGroup) v.getParent()).removeView(v); return; }
        if (v instanceof android.view.ViewGroup) for (int i = ((android.view.ViewGroup) v).getChildCount() - 1; i >= 0; i--) collect(((android.view.ViewGroup) v).getChildAt(i), to);
    }

    /** יש עוד נמענים חוץ ממני ומהשולח. */
    private boolean others(JSONObject f) {
        int n = 0;
        for (String k : new String[]{"to", "cc"}) {
            JSONArray l = f.optJSONArray(k);
            for (int i = 0; l != null && i < l.length(); i++) { String e = l.optJSONArray(i).optString(0); if (!e.equalsIgnoreCase(acc.key) && !e.equalsIgnoreCase(f.optString("f"))) n++; }
        }
        return n > 0;
    }

    private void write(JSONObject f, String kind) {
        startActivity(new Intent(this, ComposeActivity.class).putExtra("acc", acc.key).putExtra("th", th).putExtra("kind", kind).putExtra("msg", f.optString("id")));
    }

    private View folded(int n, int side) {
        LinearLayout l = Ui.row(this);
        l.setPaddingRelative(side, Ui.dp(this, 8), side, Ui.dp(this, 8));
        l.setBackground(Ui.press(null, 0));
        TextView t = Ui.text(this, String.valueOf(n), 14, Ui.SUB, true);
        t.setGravity(Gravity.CENTER);
        t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        int s = Ui.dp(this, 36);
        t.setBackground(Ui.outline(Ui.BG, s / 2f, Ui.LINE, Ui.dp(this, 1)));
        l.addView(t, Ui.lp(s, s));
        l.addView(Ui.text(this, "הודעות קודמות", 14, Ui.SUB, false), Ui.margins(Ui.grow(), Ui.dp(this, 14), 0, 0, 0));
        l.setOnClickListener(v -> { unfolded = true; draw(); });
        return l;
    }

    // ---------------------------------------------------------------- הודעה אחת

    private View card(JSONObject x, boolean is, int side, Map<String, BodyView> bodies) {
        String id = x.optString("id");
        JSONObject f = full.get(id);
        boolean small = Ui.narrow(this), draft = Store.hasLabel(x, "^r"), mine = x.optString("f").equalsIgnoreCase(acc.key);
        LinearLayout box = Ui.col(this), top = Ui.row(this);
        top.setPaddingRelative(side, Ui.dp(this, 10), side - Ui.dp(this, 10), Ui.dp(this, 10));
        top.setBackground(Ui.press(null, 0));
        AvatarView av = new AvatarView(this);
        av.set(x.optString("n"), x.optString("f"), false);
        int s = Ui.dp(this, small ? 32 : 40);
        top.addView(av, Ui.lp(s, s));
        LinearLayout words = Ui.col(this), line = Ui.row(this);
        String name = draft ? "טיוטה" : mine ? "אני" : x.optString("n").isEmpty() ? x.optString("f") : x.optString("n");
        TextView who = Ui.line(Ui.text(this, name, 15, draft ? Ui.ERROR : Ui.TEXT, true));
        line.addView(who, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP, 0));
        who.setMaxWidth(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, small ? 190 : 250));
        line.addView(Ui.line(Ui.text(this, Ui.when(x.optLong("t")), 12, Ui.SUB, false)), Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(this, 8), 0, 0, 0));
        words.addView(line, Ui.lp(Ui.MATCH, Ui.WRAP));
        LinearLayout sub = Ui.row(this);
        sub.addView(Ui.line(Ui.text(this, is ? to(f) : f == null ? "" : text(f), 13, Ui.SUB, false)), new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP, is ? 0 : 1));
        if (is && f != null) {
            sub.addView(Ui.icon(this, R.drawable.ic_expand_more, Ui.SUB), Ui.lp(Ui.dp(this, 20), Ui.dp(this, 18)));
            sub.setOnClickListener(v -> details(f));
        }
        words.addView(sub, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 3), 0, 0));
        top.addView(words, Ui.margins(Ui.grow(), Ui.dp(this, small ? 8 : 14), 0, 0, 0));
        if (is && f != null) {
            if (draft) top.addView(Ui.button(this, R.drawable.ic_edit, Ui.SUB, "עריכת הטיוטה", v -> startActivity(new Intent(this, ComposeActivity.class).putExtra("acc", acc.key).putExtra("draft", id).putExtra("th", th))));
            else {
                top.addView(Ui.flip(Ui.button(this, others(f) ? R.drawable.ic_reply_all : R.drawable.ic_reply, Ui.SUB, "השב", v -> write(f, others(f) ? "all" : "reply"))));
                top.addView(Ui.button(this, R.drawable.ic_more_vert, Ui.SUB, "עוד", v -> more(v, x, f)));
            }
        }
        top.setOnClickListener(v -> { if (!open.remove(id)) open.add(id); draw(); });
        box.addView(top, Ui.lp(Ui.MATCH, Ui.WRAP));
        if (!is) return box;
        if (f == null) {
            if (loading) {
                ProgressBar p = new ProgressBar(this);
                box.addView(p, Ui.margins(center(Ui.dp(this, 36)), 0, Ui.dp(this, 24), 0, Ui.dp(this, 24)));
            }
            return box;
        }

        String html = f.optString("h"), quote = f.optString("q");
        String all = html + (quotes.contains(id) ? quote : "");
        boolean has = BodyView.hasImages(all), images = pictures.contains(id) || Prefs.images(this) == Prefs.IMAGES_ALWAYS || Prefs.images(this) == Prefs.IMAGES_WIFI && MailLink.bridge().wifi;
        // בספאם אף פעם לא לבד
        if (Store.hasLabel(x, "^s")) images = pictures.contains(id);
        if (has && !images) {
            LinearLayout l = Ui.row(this);
            l.setPaddingRelative(side, Ui.dp(this, 6), side, Ui.dp(this, 6));
            l.addView(Ui.icon(this, R.drawable.ic_image, Ui.SUB), Ui.lp(Ui.dp(this, 22), Ui.dp(this, 22)));
            l.addView(Ui.text(this, "הצג תמונות", 14, Ui.ACCENT, true), Ui.margins(Ui.grow(), Ui.dp(this, 10), 0, 0, 0));
            l.setBackground(Ui.press(null, 0));
            l.setMinimumHeight(Ui.dp(this, 40));
            l.setOnClickListener(v -> { pictures.add(id); draw(); });
            box.addView(l, Ui.lp(Ui.MATCH, Ui.WRAP));
        }
        String tag = id + "|" + images + "|" + quotes.contains(id) + "|" + Ui.dark;
        FrameLayout body = new FrameLayout(this);
        body.setMinimumHeight(Ui.dp(this, 24));
        BodyView had = bodies.get(tag);
        if (had != null) body.addView(had, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        else {
            // המסך מופיע קודם, והרכיב הכבד אחריו
            boolean with = images;
            body.post(() -> body.postDelayed(() -> {
                if (isFinishing() || body.getWindowToken() == null) return;
                BodyView v = new BodyView(this, acc.index);
                v.setTag(tag);
                v.show(all, with);
                body.addView(v, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
            }, 60));
        }
        box.addView(body, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 2), side, Ui.dp(this, 6)));
        if (!quote.isEmpty()) {
            ImageView d = Ui.icon(this, R.drawable.ic_more_horiz, Ui.SUB);
            d.setBackground(Ui.press(Ui.round(Ui.CHIP, Ui.dp(this, 8)), Ui.dp(this, 8)));
            d.setContentDescription("הצגת הטקסט המצוטט");
            d.setOnClickListener(v -> { if (!quotes.remove(id)) quotes.add(id); draw(); });
            box.addView(d, Ui.margins(Ui.lp(Ui.dp(this, 36), Ui.dp(this, 16)), side, Ui.dp(this, 4), 0, Ui.dp(this, 10)));
        }
        JSONArray at = f.optJSONArray("at");
        for (int i = 0; at != null && i < at.length(); i++) box.addView(attachment(id, i, at.optJSONObject(i)), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 4), side, Ui.dp(this, 6)));
        return box;
    }

    private static LinearLayout.LayoutParams center(int size) { LinearLayout.LayoutParams p = Ui.lp(size, size); p.gravity = Gravity.CENTER_HORIZONTAL; return p; }

    private static String text(JSONObject f) {
        String h = f.optString("h");
        if (h.length() > 4000) h = h.substring(0, 4000);
        return h.replaceAll("(?is)<(style|script)[^>]*>.*?</\\1>", " ").replaceAll("<[^>]*>?", " ").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").replaceAll("\\s+", " ").trim();
    }

    /** "אליי", "אליי, דני" וכדומה. */
    private String to(JSONObject f) {
        if (f == null) return loading ? "טוען…" : "";
        StringBuilder b = new StringBuilder();
        boolean me = false;
        for (String k : new String[]{"to", "cc", "bcc"}) {
            JSONArray l = f.optJSONArray(k);
            for (int i = 0; l != null && i < l.length(); i++) {
                String e = l.optJSONArray(i).optString(0), n = l.optJSONArray(i).optString(1);
                if (e.equalsIgnoreCase(acc.key)) { me = true; continue; }
                b.append(b.length() > 0 ? ", " : "").append(n.isEmpty() ? e.replaceAll("@.*", "") : n.split("\\s+")[0]);
            }
        }
        return me ? "אליי" + (b.length() > 0 ? ", " + b : "") : b.length() > 0 ? "אל " + b : "";
    }

    private void details(JSONObject f) {
        StringBuilder b = new StringBuilder("מאת: ").append(f.optString("n")).append(" <").append(f.optString("f")).append(">\n");
        for (String[] k : new String[][]{{"to", "אל"}, {"cc", "עותק"}, {"bcc", "עותק מוסתר"}}) {
            JSONArray l = f.optJSONArray(k[0]);
            if (l == null || l.length() == 0) continue;
            b.append(k[1]).append(": ");
            for (int i = 0; i < l.length(); i++) b.append(i > 0 ? ", " : "").append(l.optJSONArray(i).optString(1).isEmpty() ? l.optJSONArray(i).optString(0) : l.optJSONArray(i).optString(1) + " <" + l.optJSONArray(i).optString(0) + ">");
            b.append('\n');
        }
        b.append("תאריך: ").append(Ui.whenFull(f.optLong("t")));
        TextView t = Ui.text(this, b.toString(), 14, Ui.TEXT, false);
        t.setTextIsSelectable(true);
        t.setLineSpacing(0, 1.3f);
        int p = Ui.dp(this, 20);
        t.setPaddingRelative(p, p, p, 0);
        new AlertDialog.Builder(this).setView(t).setPositiveButton("סגירה", null).show();
    }

    private void more(View v, JSONObject x, JSONObject f) {
        PopupMenu m = new PopupMenu(this, v);
        m.getMenu().add(0, 1, 0, "השב");
        if (others(f)) m.getMenu().add(0, 2, 0, "השב לכולם");
        m.getMenu().add(0, 3, 0, "העבר");
        boolean on = Store.hasLabel(x, "^t");
        m.getMenu().add(0, 4, 0, on ? "הסרת הכוכב" : "הוספת כוכב");
        m.getMenu().add(0, 5, 0, "סימון כלא נקרא מכאן");
        m.getMenu().add(0, 6, 0, "מחיקת ההודעה הזו");
        List<String> one = Collections.singletonList(x.optString("id"));
        m.setOnMenuItemClickListener(i -> {
            switch (i.getItemId()) {
                case 1: write(f, "reply"); break;
                case 2: write(f, "all"); break;
                case 3: write(f, "forward"); break;
                case 4: st.act(acc, on ? "unstar" : "star", "", Collections.singletonList(row), one); break;
                case 5: { List<String> ids = Store.ids(row); st.act(acc, "unread", "", Collections.singletonList(row), ids.subList(ids.indexOf(one.get(0)), ids.size())); finish(); break; }
                case 6: st.act(acc, "trash", "", Collections.singletonList(row), one); if (Store.ids(row).size() == 1) finish(); break;
            }
            return true;
        });
        m.show();
    }

    // ---------------------------------------------------------------- קובץ מצורף

    private View attachment(String msg, int i, JSONObject a) {
        String name = a.optString("n"), type = a.optString("ty");
        LinearLayout l = Ui.row(this);
        l.setBackground(Ui.press(Ui.outline(0, Ui.dp(this, 12), Ui.LINE, Ui.dp(this, 1)), Ui.dp(this, 12)));
        l.setPaddingRelative(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        l.addView(Ui.icon(this, RowView.icon(name, type), RowView.tint(name, type)), Ui.lp(Ui.dp(this, 28), Ui.dp(this, 28)));
        LinearLayout w = Ui.col(this);
        TextView n = Ui.line(Ui.text(this, name, 14, Ui.TEXT, false));
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        TextView size = Ui.line(Ui.text(this, Ui.size(a.optLong("sz")), 12, Ui.SUB, false));
        w.addView(n, Ui.lp(Ui.MATCH, Ui.WRAP));
        w.addView(size, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 3), 0, 0));
        l.addView(w, Ui.margins(Ui.grow(), Ui.dp(this, 12), 0, 0, 0));
        l.addView(Ui.button(this, R.drawable.ic_file_download, Ui.SUB, "שמירה בהורדות", v -> file(msg, i, a, size, true)));
        l.setOnClickListener(v -> file(msg, i, a, size, false));
        return l;
    }

    private void file(String msg, int i, JSONObject a, TextView status, boolean save) {
        if (save && Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29 && checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, 2);
            return;
        }
        if (status.getTag() != null) return; // כבר יורד
        status.setTag(true);
        File f = Files.of(this, msg, i, a.optString("n"));
        long all = Math.max(1, a.optLong("sz"));
        new Thread(() -> {
            String err = null;
            try {
                if (!f.isFile()) {
                    long[] last = {0};
                    MailLink.download(a.optString("u"), acc.index, f, n -> {
                        long now = System.currentTimeMillis();
                        if (now - last[0] < 300) return;
                        last[0] = now;
                        runOnUiThread(() -> status.setText("מוריד… " + Math.min(99, n * 100 / all) + "%"));
                    });
                }
                if (save) Files.save(this, f, a.optString("ty"));
            } catch (IOException e) { err = e.getMessage() == null ? "ההורדה נכשלה" : e.getMessage(); }
            String why = err;
            runOnUiThread(() -> {
                status.setTag(null);
                status.setText(Ui.size(a.optLong("sz")));
                if (isFinishing()) return;
                if (why != null) MailLink.toast(this, why);
                else if (save) MailLink.toast(this, "נשמר בהורדות");
                else try { Files.open(this, f, a.optString("ty")); } catch (ActivityNotFoundException e) { MailLink.toast(this, "אין אפליקציה שפותחת את הקובץ הזה"); }
            });
        }).start();
    }
}
