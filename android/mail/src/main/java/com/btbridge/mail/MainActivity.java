package com.btbridge.mail;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** רשימת הדואר, במראה של ג'ימייל. */
public final class MainActivity extends Screen implements Store.Listener, MailLink.Listener, RowView.Taps, MailList.Moves {
    private Store st;
    private Folder folder = Folder.PRIMARY;
    /** התיבה שהייתה לפני החיפוש. */
    private Folder before;
    private boolean typing;
    private static boolean warm;
    /** כמה מסכים כאלה קיימים, ואם המסך הזה מיותר ונסגר מיד. */
    private static int alive;
    private boolean extra, offering;

    private Drawer drawer;
    private FrameLayout root;
    private MailList list;
    private LinearLayout bar, picks, filters, strip, fab;
    private HorizontalScrollView filterBox;
    private FrameLayout topBox;
    private EditText query;
    private ImageView menu, clear;
    private AvatarView me;
    private TextView title, stripText, stripFix, picked, fabText, foot;
    private View snack;
    private final Rows rows = new Rows();
    private List<JSONObject> shown = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private final Set<String> on = new LinkedHashSet<>();
    private boolean loading, asked, barAway;
    private String failed;
    private final Handler h = new Handler(Looper.getMainLooper());

    private static final String[][] FILTERS = {{"has:attachment", "עם קובץ מצורף"}, {"is:unread", "לא נקראו"}, {"is:starred", "עם כוכב"}, {"newer_than:7d", "מהשבוע האחרון"}, {"in:sent", "ששלחתי"}};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // "פתיחה" בסוף התקנה נראית לאנדרואיד אחרת מהקשה על הסמל, והוא מוסיף רשימה שנייה מעל מה שפתוח. נשאר מה שהיה
        extra = b == null && alive > 0 && !isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction());
        if (extra) { finish(); return; }
        alive++;
        Ui.load(this);
        st = Store.get(this);
        if (b != null) folder = Folder.of(b.getString("q", "@primary"), labels());
        build();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED && Prefs.notifyWhat(this) != Prefs.NONE)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        from(getIntent());
    }

    private List<String[]> labels() { Store.Account a = st.current(); return a == null ? new ArrayList<>() : a.labels; }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); if (!search()) b.putString("q", folder.q); }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        from(i);
    }

    /** מהתראה: לפתוח חשבון ותיבה. ומכתיבה: אפשרות לבטל את השליחה. */
    private void from(Intent i) {
        if (i == null) return;
        String acc = i.getStringExtra("acc"), sent = i.getStringExtra("sent");
        if (acc != null && st.account(acc) != null) { Prefs.set(this, "account", acc); go(Folder.OUTBOX.equals(i.getStringExtra("box")) ? Folder.of(Folder.OUTBOX, new ArrayList<>()) : Folder.PRIMARY); }
        if (sent != null) undoSend(sent);
        i.removeExtra("sent");
        i.removeExtra("box");
        i.removeExtra("acc");
    }

    // ---------------------------------------------------------------- בנייה

    private void build() {
        Ui.window(this, Ui.BG);
        boolean small = Ui.narrow(this);
        int barH = Ui.dp(this, small ? 42 : 50), side = Ui.dp(this, small ? 8 : 16), space = Ui.dp(this, small ? 54 : 66);
        root = new FrameLayout(this);
        list = new MailList(this, this);
        list.setPaddingRelative(0, space, 0, Ui.dp(this, 88));
        LinearLayout head = Ui.col(this);
        strip = Ui.row(this);
        strip.setBackground(Ui.round(Ui.PANEL, Ui.dp(this, 12)));
        strip.setPaddingRelative(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4));
        strip.setMinimumHeight(Ui.dp(this, 40));
        stripText = Ui.text(this, "", 13, Ui.TEXT, false);
        stripFix = Ui.text(this, "", 14, Ui.ACCENT, true);
        stripFix.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        stripFix.setBackground(Ui.press(null, Ui.dp(this, 16)));
        stripFix.setOnClickListener(v -> MailLink.fix(this));
        strip.addView(stripText, Ui.grow());
        strip.addView(stripFix);
        head.addView(strip, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 4), side, Ui.dp(this, 4)));
        title = Ui.text(this, "", 13, Ui.SUB, false);
        head.addView(title, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 10), side, Ui.dp(this, 8)));
        list.addHeaderView(head, null, false);
        foot = Ui.text(this, "", 14, Ui.SUB, false);
        foot.setGravity(Gravity.CENTER);
        foot.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        foot.setPaddingRelative(side, Ui.dp(this, 24), side, Ui.dp(this, 24));
        LinearLayout footBox = Ui.col(this);
        footBox.addView(foot, Ui.lp(Ui.MATCH, Ui.WRAP));
        list.addFooterView(footBox, null, false);
        list.setAdapter(rows);
        root.addView(list, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));

        // סרגל החיפוש
        topBox = new FrameLayout(this);
        LinearLayout tops = Ui.col(this);
        bar = Ui.row(this);
        bar.setBackground(Ui.round(Ui.FIELD, barH / 2f));
        menu = Ui.button(this, R.drawable.ic_menu, Ui.TEXT, "תפריט", v -> { if (search()) endSearch(); else drawer.set(true); });
        query = new EditText(this);
        query.setBackground(null);
        query.setHint("חיפוש באימייל");
        query.setHintTextColor(Ui.SUB);
        query.setTextColor(Ui.TEXT);
        query.setTextSize(small ? 14.5f : 16);
        query.setSingleLine(true);
        query.setPaddingRelative(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        query.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setFocusable(false);
        query.setOnClickListener(v -> beginSearch());
        query.setOnEditorActionListener((v, a, e) -> { if (a == EditorInfo.IME_ACTION_SEARCH || e != null && e.getAction() == 0) runSearch(); return true; });
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { clear.setVisibility(search() && s.length() > 0 ? View.VISIBLE : View.GONE); }
            @Override public void afterTextChanged(Editable e) { }
        });
        clear = Ui.button(this, R.drawable.ic_close, Ui.SUB, "ניקוי", v -> { query.setText(""); beginSearch(); });
        clear.setVisibility(View.GONE);
        me = new AvatarView(this);
        me.setContentDescription("חשבון והגדרות");
        me.setOnClickListener(v -> accounts());
        bar.addView(menu);
        bar.addView(query, new LinearLayout.LayoutParams(0, Ui.MATCH, 1));
        bar.addView(clear);
        int av = Ui.dp(this, small ? 28 : 32);
        bar.addView(me, Ui.margins(Ui.lp(av, av), Ui.dp(this, 4), 0, Ui.dp(this, small ? 7 : 9), 0));
        tops.addView(bar, Ui.margins(Ui.lp(Ui.MATCH, barH), side, Ui.dp(this, small ? 6 : 8), side, Ui.dp(this, small ? 4 : 6)));
        filterBox = new HorizontalScrollView(this);
        filterBox.setHorizontalScrollBarEnabled(false);
        filterBox.setBackgroundColor(Ui.BG);
        filters = Ui.row(this);
        filters.setPaddingRelative(side, Ui.dp(this, 2), side, Ui.dp(this, 6));
        filterBox.addView(filters);
        filterBox.setVisibility(View.GONE);
        tops.addView(filterBox, Ui.lp(Ui.MATCH, Ui.WRAP));
        topBox.addView(tops, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));

        // סרגל הבחירה
        picks = Ui.row(this);
        picks.setBackgroundColor(Ui.BG);
        picks.setClickable(true);
        picks.setVisibility(View.GONE);
        topBox.addView(picks, new FrameLayout.LayoutParams(Ui.MATCH, space));
        root.addView(topBox, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));

        // כתיבה
        fab = Ui.row(this);
        fab.setGravity(Gravity.CENTER);
        fab.setBackground(Ui.press(Ui.round(Ui.FAB, Ui.dp(this, 16)), Ui.dp(this, 16)));
        if (Build.VERSION.SDK_INT >= 21) fab.setElevation(Ui.dp(this, 4));
        fab.setPaddingRelative(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        fab.addView(Ui.icon(this, R.drawable.ic_edit, Ui.ON_FAB), Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        fabText = Ui.text(this, "כתיבה", 14.5f, Ui.ON_FAB, true);
        fab.addView(fabText, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(this, 10), 0, Ui.dp(this, 4), 0));
        // במסך צר מאוד הכפתור הרחב מסתיר שורה שלמה
        if (small) fabText.setVisibility(View.GONE);
        fab.setContentDescription("כתיבה");
        fab.setOnClickListener(v -> { if (st.current() == null) MailLink.toast(this, "עוד אין חשבון מחובר"); else startActivity(new Intent(this, ComposeActivity.class)); });
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(Ui.WRAP, Ui.dp(this, 56), Gravity.BOTTOM | Gravity.LEFT);
        fp.leftMargin = fp.bottomMargin = Ui.dp(this, small ? 10 : 16);
        root.addView(fab, fp);

        drawer = new Drawer(this, root);
        Ui.insets(drawer);
        setContentView(drawer);
        refreshAll();
    }

    // ---------------------------------------------------------------- חיים

    @Override
    protected void onStart() {
        super.onStart();
        st.listen(this, true);
        MailLink.listen(this, true);
        boolean was = Ui.dark;
        Ui.load(this);
        if (was != Ui.dark) { recreate(); return; }
        MailLink.poll();
        load(false);
        refreshAll();
        ask();
        Drafts.left = this::offer;
        offer();
        // רכיב הדפדפן של ההודעות נטען לאט בפעם הראשונה. מתחילים כבר כאן, ברקע
        if (!warm) { warm = true; new Thread(() -> { try { android.webkit.WebSettings.getDefaultUserAgent(getApplicationContext()); } catch (Exception ignored) { } }).start(); }
    }

    @Override
    protected void onStop() {
        super.onStop();
        st.listen(this, false);
        MailLink.listen(this, false);
        Drafts.left = null;
    }

    @Override protected void onDestroy() { super.onDestroy(); if (!extra) alive--; }

    /** מסך כתיבה נסגר בלי "חזור", למשל כשפתחו התראה באמצע: מה שנכתב בו מחכה כאן. סגירת החלון משאירה את זה לפעם הבאה. */
    private void offer() {
        JSONObject o = offering || isFinishing() ? null : Drafts.waiting(this);
        if (o == null) return;
        offering = true;
        String s = o.optString("s").isEmpty() ? o.optString("text").trim() : o.optString("s");
        new AlertDialog.Builder(this).setTitle("הודעה שלא הסתיימה").setMessage(s.isEmpty() ? "(ללא נושא)" : s.length() > 80 ? s.substring(0, 80) + "…" : s)
                .setPositiveButton("המשך כתיבה", (d, w) -> ComposeActivity.again(this, o))
                .setNegativeButton("שמירה כטיוטה", (d, w) -> {
                    try { o.put("at", 0); } catch (JSONException ignored) { }
                    st.outAdd(o);
                    Drafts.drop(this, o.optString("key"));
                    MailLink.flush();
                    if (!MailLink.ready()) MailLink.toast(this, "הטיוטה תישמר בג'ימייל כשיהיה חיבור למחשב");
                })
                .setNeutralButton("מחיקה", (d, w) -> Drafts.delete(this, o))
                .setOnDismissListener(d -> offering = false).show();
    }

    @Override public void onMailChanged() { refreshAll(); }

    @Override
    public void onLinkChanged() {
        refreshAll();
        if (MailLink.ready()) load(false);
        ask();
    }

    /** בהפעלה הראשונה: על מה להתריע. */
    private void ask() {
        if (asked || Prefs.notifyWhat(this) != Prefs.ASK || !MailLink.ready() || st.current() == null) return;
        asked = true;
        new AlertDialog.Builder(this).setTitle("על אילו הודעות להתריע?").setCancelable(false)
                .setItems(new String[]{"רק \"ראשי\" (בלי פרסומות ועדכונים)", "כל הדואר הנכנס", "בלי התראות"}, (d, i) -> { Prefs.set(this, "notifyWhat", i + 1); MailLink.toast(this, "אפשר לשנות בהגדרות"); }).show();
    }

    @Override
    public void onBackPressed() {
        if (drawer.isOpen()) drawer.set(false);
        else if (!selected.isEmpty()) { selected.clear(); refreshAll(); }
        else if (search()) endSearch();
        else if (folder != Folder.PRIMARY) go(Folder.PRIMARY);
        else super.onBackPressed();
    }

    // ---------------------------------------------------------------- טעינה

    private void go(Folder f) {
        folder = f;
        if (f.q.equals(Folder.OUTBOX)) Notifier.seen(this);
        selected.clear();
        failed = null;
        loading = false;
        list.setBusy(false);
        list.setSelection(0);
        showBar(true);
        load(false);
        refreshAll();
    }

    /** מבקש מהמחשב את תחילת הרשימה, אם עוד לא הגיעה בהפעלה הזו. */
    private void load(boolean again) {
        Store.Account a = st.current();
        if (a == null || folder.q.equals(Folder.OUTBOX) || typing && query.length() == 0 && on.isEmpty()) { list.setBusy(false); return; }
        if (!again && System.currentTimeMillis() - st.box(a, folder).at < 5 * 60_000) return;
        fetch(a, true);
    }

    private void fetch(Store.Account a, boolean first) {
        if (loading && !first || !MailLink.ready()) { list.setBusy(false); return; }
        loading = true;
        failed = null;
        Folder f = folder;
        JSONObject o = new JSONObject();
        try {
            o.put("acc", a.key).put("q", f.q).put("n", 25);
            if (!first && !shown.isEmpty()) o.put("before", shown.get(shown.size() - 1).optLong("t"));
        } catch (JSONException ignored) { }
        MailLink.ask("list", o, (r, err) -> {
            if (r != null) st.page(a, f, r.optJSONArray("items"), r.optBoolean("more"), first);
            if (f != folder) return;
            loading = false;
            failed = err;
            list.setBusy(false);
            refreshAll();
        });
        foot();
    }

    @Override
    public void refresh() {
        if (!MailLink.ready()) { list.setBusy(false); String p = MailLink.problem(); if (p != null) MailLink.toast(this, p); return; }
        MailLink.poll();
        load(true);
    }

    private void refreshAll() {
        Store.Account a = st.current();
        String p = MailLink.problem();
        if (p == null && a != null && MailLink.self.pending.length() > 0) for (int i = 0; i < MailLink.self.pending.length(); i++) if (MailLink.self.pending.optJSONObject(i).optInt("i") == a.index) p = MailLink.self.pending.optJSONObject(i).optString("st");
        strip.setVisibility(p == null ? View.GONE : View.VISIBLE);
        stripText.setText(p);
        String fix = MailLink.fixText();
        stripFix.setVisibility(fix == null ? View.GONE : View.VISIBLE);
        stripFix.setText(fix);
        title.setText(search() ? (typing && shown.isEmpty() && query.length() == 0 ? "" : "תוצאות חיפוש") : folder == Folder.PRIMARY && a != null && a.tabs.isEmpty() ? "דואר נכנס" : folder.title);
        me.set(a == null ? "" : a.name, a == null ? "" : a.key, false);
        shown = a == null || typing && folder.q.isEmpty() ? new ArrayList<>() : folder.q.equals(Folder.OUTBOX) ? outRows(a) : st.list(a, folder);
        Set<String> have = new LinkedHashSet<>();
        for (JSONObject r : shown) have.add(r.optString("th"));
        selected.retainAll(have);
        rows.notifyDataSetChanged();
        picks();
        foot();
        if (a != null) panel(a);
    }

    private void foot() {
        String s = "";
        Store.Account a = st.current();
        if (a == null) s = MailLink.problem() == null ? "טוען…" : "";
        else if (typing && folder.q.isEmpty()) s = "";
        else if (loading) s = "טוען…";
        else if (failed != null) s = failed;
        else if (shown.isEmpty()) s = folder.q.equals(Folder.OUTBOX) ? "אין דואר שמחכה לשליחה" : MailLink.ready() ? search() ? "לא נמצאו תוצאות" : "אין כאן כלום" : "";
        foot.setText(s);
        foot.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** הדואר היוצא, כשורות. */
    private List<JSONObject> outRows(Store.Account a) {
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject o : st.outbox(a.key)) {
            String state = o.optString("state"), to = "";
            JSONArray t = o.optJSONArray("to");
            for (int i = 0; t != null && i < t.length(); i++) to += (i > 0 ? ", " : "") + (t.optJSONArray(i).optString(1).isEmpty() ? t.optJSONArray(i).optString(0) : t.optJSONArray(i).optString(1));
            try {
                l.add(new JSONObject().put("th", "out:" + o.optString("key")).put("s", o.optString("s")).put("t", o.optLong("at"))
                        .put("sn", state.equals("failed") ? "לא נשלחה: " + o.optString("err") : state.equals("sending") ? "נשלחת עכשיו…" : state.equals("held") ? "לא תישלח לבד"
                                : !MailLink.ready(a.key) ? MailLink.when() : o.optInt("tries") > 0 ? "עוד לא נשלחה. המחשב ינסה שוב" : "מחכה לשליחה")
                        .put("m", new JSONArray().put(new JSONObject().put("id", o.optString("key")).put("f", to).put("n", "אל: " + to).put("l", new JSONArray()))));
            } catch (JSONException ignored) { }
        }
        return l;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup g) {
            RowView v = old instanceof RowView ? (RowView) old : new RowView(MainActivity.this, MainActivity.this);
            Store.Account a = st.current();
            if (a != null && i < shown.size()) v.show(shown.get(i), a, st, folder, selected.contains(shown.get(i).optString("th")), Prefs.swipeDeletes(MainActivity.this) || !folder.inbox());
            // סוף הרשימה מתקרב: מביאים עוד
            if (a != null && i >= shown.size() - 4 && !loading && failed == null && !folder.q.equals(Folder.OUTBOX) && st.box(a, folder).at > 0 && st.box(a, folder).more) h.post(() -> { if (!loading) fetch(a, false); });
            return v;
        }
    }

    // ---------------------------------------------------------------- הסרגל והכפתור בגלילה

    @Override
    public void scrolled(int dy) {
        if (selected.isEmpty() && !search()) { if (dy > 6 && list.getFirstVisiblePosition() > 0) showBar(false); else if (dy < -6) showBar(true); }
        if (Math.abs(dy) > 6) fabText.setVisibility(dy > 0 || Ui.narrow(this) ? View.GONE : View.VISIBLE);
    }

    private void showBar(boolean show) {
        if (show != barAway) return;
        barAway = !show;
        topBox.animate().translationY(show ? 0 : -topBox.getHeight()).setDuration(180).start();
    }

    // ---------------------------------------------------------------- שורות

    @Override
    public void open(JSONObject row) {
        if (!selected.isEmpty()) { pick(row); return; }
        String th = row.optString("th");
        if (th.startsWith("out:")) { outTap(th.substring(4)); return; }
        Store.Account a = st.current();
        if (a == null) return;
        JSONArray m = row.optJSONArray("m");
        // טיוטה שעומדת לבדה נפתחת לכתיבה
        if (m.length() == 1 && Store.hasLabel(m.optJSONObject(0), "^r")) {
            startActivity(new Intent(this, ComposeActivity.class).putExtra("draft", m.optJSONObject(0).optString("id")).putExtra("th", th));
            return;
        }
        startActivity(new Intent(this, ThreadActivity.class).putExtra("acc", a.key).putExtra("th", th).putExtra("q", folder.q));
    }

    @Override
    public void pick(JSONObject row) {
        String th = row.optString("th");
        if (th.startsWith("out:")) return;
        if (!selected.remove(th)) selected.add(th);
        showBar(true);
        refreshAll();
    }

    @Override
    public void star(JSONObject row, boolean on) {
        if (row.optString("th").startsWith("out:")) return;
        List<String> ids = Store.ids(row);
        // הכוכב על ההודעה האחרונה. ההסרה מכולן
        st.act(st.current(), on ? "star" : "unstar", "", Collections.singletonList(row), on ? ids.subList(ids.size() - 1, ids.size()) : null);
    }

    @Override public boolean swipes(View v) { return selected.isEmpty() && !((RowView) v).row.optString("th").startsWith("out:") && !folder.label.equals("^k"); }

    @Override
    public void swiped(View v) { act(Prefs.swipeDeletes(this) || !folder.inbox() ? "trash" : "archive", "", Collections.singletonList(((RowView) v).row)); }

    private void outTap(String key) {
        for (JSONObject o : st.outAll()) {
            if (!o.optString("key").equals(key)) continue;
            if (o.optString("state").equals("sending")) { MailLink.toast(this, "ההודעה נשלחת עכשיו"); return; }
            boolean ready = MailLink.ready(o.optString("acc")), waits = o.optString("state").equals("wait");
            List<String> names = new ArrayList<>();
            List<Runnable> does = new ArrayList<>();
            if (ready || !waits) { names.add(ready ? "שליחה עכשיו" : "לשלוח כשהמחשב יתחבר"); does.add(() -> outSet(o, "wait")); }
            if (waits) { names.add("לא לשלוח לבד"); does.add(() -> outSet(o, "held")); }
            names.add("עריכה"); does.add(() -> { if (st.outTake(o)) ComposeActivity.again(this, o); else MailLink.toast(this, "ההודעה כבר נשלחת"); });
            names.add("ביטול ומחיקה"); does.add(() -> { if (!st.outTake(o)) MailLink.toast(this, "ההודעה כבר נשלחת"); });
            new AlertDialog.Builder(this).setTitle(o.optString("s").isEmpty() ? "(ללא נושא)" : o.optString("s"))
                    .setItems(names.toArray(new String[0]), (d, i) -> does.get(i).run()).show();
            return;
        }
    }

    /** wait: לשלוח עכשיו, או כשהמחשב יתחבר. held: לא לשלוח לבד. */
    private void outSet(JSONObject o, String state) {
        synchronized (o) {
            if (o.optString("state").equals("sending") || o.optString("state").equals("back")) { MailLink.toast(this, "ההודעה כבר נשלחת"); return; }
            try { o.put("state", state).put("at", state.equals("wait") ? 0 : o.optLong("at")).put("asked", state.equals("wait")).put("tries", 0).put("err", ""); } catch (JSONException ignored) { }
        }
        st.outChanged();
        MailLink.flush();
    }

    // ---------------------------------------------------------------- בחירה ופעולות

    private List<JSONObject> chosen() {
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject r : shown) if (selected.contains(r.optString("th"))) l.add(r);
        return l;
    }

    private void picks() {
        boolean any = !selected.isEmpty();
        picks.setVisibility(any ? View.VISIBLE : View.GONE);
        if (!any) { picks.removeAllViews(); return; }
        picks.removeAllViews();
        boolean trash = folder.label.equals("^k"), spam = folder.label.equals("^s"), unread = false;
        for (JSONObject r : chosen()) unread |= st.unread(r);
        picks.addView(Ui.flip(Ui.button(this, R.drawable.ic_arrow_back, Ui.TEXT, "ביטול הבחירה", v -> onBackPressed())));
        picked = Ui.text(this, String.valueOf(selected.size()), 18, Ui.TEXT, false);
        picks.addView(picked, Ui.margins(Ui.grow(), Ui.dp(this, 8), 0, 0, 0));
        if (folder.inbox()) picks.addView(Ui.button(this, R.drawable.ic_archive, Ui.TEXT, "ארכיון", v -> act("archive", "", chosen())));
        if (trash || spam) picks.addView(Ui.button(this, R.drawable.ic_move_to_inbox, Ui.TEXT, "העברה לדואר הנכנס", v -> act(spam ? "notspam" : "inbox", "", chosen())));
        if (!trash) picks.addView(Ui.button(this, R.drawable.ic_delete, Ui.TEXT, "מחיקה", v -> act("trash", "", chosen())));
        boolean u = unread;
        picks.addView(Ui.button(this, u ? R.drawable.ic_drafts : R.drawable.ic_mark_email_unread, Ui.TEXT, u ? "סימון כנקרא" : "סימון כלא נקרא", v -> act(u ? "read" : "unread", "", chosen())));
        picks.addView(Ui.button(this, R.drawable.ic_more_vert, Ui.TEXT, "עוד", v -> {
            PopupMenu m = new PopupMenu(this, v);
            m.getMenu().add(0, 1, 0, "בחירת הכול");
            m.getMenu().add(0, 2, 0, "הוספת כוכב");
            m.getMenu().add(0, 3, 0, "הסרת כוכב");
            if (!labels().isEmpty()) m.getMenu().add(0, 4, 0, "שינוי תוויות");
            if (!folder.inbox() && !trash && !spam) m.getMenu().add(0, 5, 0, "העברה לדואר הנכנס");
            if (!spam) m.getMenu().add(0, 6, 0, "דיווח על ספאם");
            m.setOnMenuItemClickListener(i -> {
                switch (i.getItemId()) {
                    case 1: for (JSONObject r : shown) selected.add(r.optString("th")); refreshAll(); break;
                    case 2: act("star", "", chosen()); break;
                    case 3: act("unstar", "", chosen()); break;
                    case 4: labels(this, st, st.current(), chosen(), () -> { selected.clear(); refreshAll(); }); break;
                    case 5: act("inbox", "", chosen()); break;
                    case 6: act("spam", "", chosen()); break;
                }
                return true;
            });
            m.show();
        }));
    }

    private void act(String what, String label, List<JSONObject> on) {
        Store.Account a = st.current();
        if (a == null || on.isEmpty()) return;
        // כוכב: רק על ההודעה האחרונה בכל שיחה
        if (what.equals("star")) for (JSONObject r : on) star(r, true);
        else st.act(a, what, label, on, null);
        selected.clear();
        String undo = what.equals("archive") ? "inbox" : what.equals("trash") || what.equals("spam") ? folder.inbox() ? "inbox" : null : null;
        String said = done(what, on.size());
        if (said != null) snack(said, undo == null ? null : "ביטול", () -> st.act(a, undo, "", on, null));
        refreshAll();
    }

    static String done(String what, int n) {
        switch (what) {
            case "archive": return n == 1 ? "הועבר לארכיון" : n + " שיחות הועברו לארכיון";
            case "trash": return n == 1 ? "הועבר לאשפה" : n + " שיחות הועברו לאשפה";
            case "spam": return "דווח כספאם";
            case "inbox": case "notspam": return "הועבר לדואר הנכנס";
            default: return null;
        }
    }

    /** חלון לשינוי התוויות של כמה שיחות. */
    static void labels(Activity c, Store st, Store.Account a, List<JSONObject> on, Runnable then) {
        int n = a.labels.size();
        String[] names = new String[n];
        boolean[] was = new boolean[n], now = new boolean[n];
        for (int i = 0; i < n; i++) {
            names[i] = a.labels.get(i)[1];
            was[i] = !on.isEmpty();
            for (JSONObject r : on) was[i] &= Store.has(r, a.labels.get(i)[0]);
            now[i] = was[i];
        }
        new AlertDialog.Builder(c).setTitle("תוויות").setMultiChoiceItems(names, now, (d, i, v) -> now[i] = v)
                .setPositiveButton("אישור", (d, w) -> {
                    for (int i = 0; i < n; i++) if (now[i] != was[i]) st.act(a, now[i] ? "label" : "unlabel", a.labels.get(i)[0], on, null);
                    if (then != null) then.run();
                }).setNegativeButton("ביטול", null).show();
    }

    // ---------------------------------------------------------------- פס למטה

    private void snack(String text, String button, Runnable run) {
        hideSnack();
        LinearLayout l = Ui.row(this);
        l.setBackground(Ui.round(Ui.SNACK, Ui.dp(this, 6)));
        l.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        l.setMinimumHeight(Ui.dp(this, 48));
        if (Build.VERSION.SDK_INT >= 21) l.setElevation(Ui.dp(this, 6));
        l.addView(Ui.text(this, text, 14, Ui.dark ? 0xFF1F1F1F : 0xFFF2F2F2, false), Ui.grow());
        if (button != null) {
            TextView t = Ui.text(this, button, 14, Ui.ON_SNACK, true);
            t.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
            t.setBackground(Ui.press(null, Ui.dp(this, 6)));
            t.setOnClickListener(v -> { hideSnack(); run.run(); });
            l.addView(t);
        }
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM);
        int m = Ui.dp(this, 8);
        p.setMargins(m, m, m, m);
        root.addView(l, p);
        snack = l;
        fab.animate().translationY(-Ui.dp(this, 58)).setDuration(150).start();
        h.postDelayed(hide, 5000);
    }

    private final Runnable hide = this::hideSnack;

    private void hideSnack() {
        h.removeCallbacks(hide);
        if (snack == null) return;
        root.removeView(snack);
        snack = null;
        fab.animate().translationY(0).setDuration(150).start();
    }

    private void undoSend(String key) {
        JSONObject mine = null;
        for (JSONObject o : st.outAll()) if (o.optString("key").equals(key)) mine = o;
        boolean held = mine != null && mine.optString("state").equals("held");
        snack(held ? "נשמרה ב\"דואר יוצא\", ולא תישלח לבד" : mine == null || MailLink.ready(mine.optString("acc")) ? "שולח…" : MailLink.when(), "ביטול", () -> {
            for (JSONObject o : st.outAll()) {
                if (!o.optString("key").equals(key)) continue;
                if (!st.outTake(o)) break;
                ComposeActivity.again(this, o);
                return;
            }
            MailLink.toast(this, "ההודעה כבר נשלחה");
        });
    }

    // ---------------------------------------------------------------- חיפוש

    private boolean search() { return typing; }

    private void beginSearch() {
        if (!typing) { before = folder; typing = true; folder = Folder.search(""); selected.clear(); }
        query.setFocusableInTouchMode(true);
        query.setFocusable(true);
        query.requestFocus();
        menu.setImageResource(R.drawable.ic_arrow_back);
        Ui.flip(menu);
        me.setVisibility(View.GONE);
        filterBox.setVisibility(View.VISIBLE);
        fab.setVisibility(View.GONE);
        list.setPaddingRelative(0, Ui.dp(this, Ui.narrow(this) ? 92 : 106), 0, Ui.dp(this, 88));
        filters();
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(query, 0);
        refreshAll();
    }

    private void endSearch() {
        typing = false;
        on.clear();
        query.setText("");
        query.clearFocus();
        query.setFocusable(false);
        menu.setImageResource(R.drawable.ic_menu);
        menu.setScaleX(1);
        me.setVisibility(View.VISIBLE);
        filterBox.setVisibility(View.GONE);
        fab.setVisibility(View.VISIBLE);
        list.setPaddingRelative(0, Ui.dp(this, Ui.narrow(this) ? 54 : 66), 0, Ui.dp(this, 88));
        keyboardAway();
        go(before == null ? Folder.PRIMARY : before);
    }

    private void keyboardAway() { ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(query.getWindowToken(), 0); }

    private void runSearch() {
        StringBuilder q = new StringBuilder(query.getText().toString().trim());
        if (q.toString().startsWith("@")) q.insert(0, " "); // לא שם של תיבה
        for (String f : on) q.append(' ').append(f);
        keyboardAway();
        if (q.toString().trim().isEmpty()) { folder = Folder.search(""); refreshAll(); return; }
        go(Folder.search(q.toString()));
    }

    private void filters() {
        filters.removeAllViews();
        for (String[] f : FILTERS) {
            boolean is = on.contains(f[0]);
            TextView t = Ui.text(this, f[1], 13, is ? Ui.ON_PICK : Ui.TEXT, false);
            int r = Ui.dp(this, 8);
            t.setBackground(Ui.press(is ? Ui.round(Ui.PICK, r) : Ui.outline(0, r, Ui.dark ? 0xFF5F6368 : 0xFFC4C7C5, Ui.dp(this, 1)), r));
            t.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
            t.setOnClickListener(v -> { if (!on.remove(f[0])) on.add(f[0]); filters(); runSearch(); });
            filters.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 8), 0));
        }
    }

    // ---------------------------------------------------------------- תפריט הצד

    private void panel(Store.Account a) {
        LinearLayout l = Ui.col(this);
        l.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 16));
        TextView name = Ui.text(this, "גשר מייל", 21, Ui.ACCENT, false);
        l.addView(name, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), Ui.dp(this, 14), Ui.dp(this, 14), 0, Ui.dp(this, 14)));
        if (a.tabs.isEmpty()) l.addView(item(a, new Folder(Folder.PRIMARY.q, "דואר נכנס", R.drawable.ic_inbox, Folder.PRIMARY.label)));
        else {
            l.addView(item(a, Folder.PRIMARY));
            for (Folder f : Folder.TABS) if (a.tabs.contains(f.q)) l.addView(item(a, f));
            section(l, "כל התוויות");
            l.addView(item(a, Folder.INBOX));
        }
        for (Folder f : Folder.REST) l.addView(item(a, f));
        if (!a.labels.isEmpty()) {
            section(l, "תוויות");
            for (String[] x : a.labels) l.addView(item(a, Folder.label(x[0], x[1])));
        }
        View line = Ui.line(this);
        l.addView(line, Ui.margins(Ui.lp(Ui.MATCH, Ui.dp(this, 1)), 0, Ui.dp(this, 8), 0, Ui.dp(this, 8)));
        l.addView(entry(R.drawable.ic_settings, "הגדרות", "", false, () -> startActivity(new Intent(this, SettingsActivity.class))));
        int y = drawer.panel.getScrollY();
        drawer.panel.removeAllViews();
        drawer.panel.addView(l);
        drawer.panel.scrollTo(0, y);
    }

    private void section(LinearLayout l, String s) {
        l.addView(Ui.text(this, s, 13, Ui.SUB, true), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), Ui.dp(this, 16), Ui.dp(this, 14), 0, Ui.dp(this, 8)));
    }

    private View item(Store.Account a, Folder f) {
        int n = st.unreadIn(a, f);
        View v = entry(f.icon, f.title, n == 0 ? "" : n > 99 && !f.q.equals(Folder.OUTBOX) ? "99+" : String.valueOf(n), !search() && f.q.equals(folder.q), () -> { if (search()) endSearch(); go(Folder.of(f.q, a.labels)); });
        if (f.q.equals("@sent")) Ui.flip((ImageView) ((LinearLayout) v).getChildAt(0));
        return v;
    }

    private View entry(int icon, String text, String count, boolean is, Runnable run) {
        LinearLayout l = Ui.row(this);
        int hgt = Ui.dp(this, Ui.narrow(this) ? 44 : 50);
        l.setBackground(Ui.press(Ui.round(is ? Ui.PICK : 0, hgt / 2f), hgt / 2f));
        l.setPaddingRelative(Ui.dp(this, 14), 0, Ui.dp(this, 18), 0);
        int c = is ? Ui.ON_PICK : Ui.TEXT;
        l.addView(Ui.icon(this, icon, is ? Ui.ON_PICK : Ui.SUB), Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        l.addView(Ui.line(Ui.text(this, text, 14.5f, c, is)), Ui.margins(Ui.grow(), Ui.dp(this, 14), 0, 0, 0));
        if (!count.isEmpty()) l.addView(Ui.text(this, count, 12.5f, c, is));
        l.setOnClickListener(v -> { drawer.set(false); run.run(); });
        l.setLayoutParams(Ui.lp(Ui.MATCH, hgt));
        return l;
    }

    // ---------------------------------------------------------------- חשבונות

    private void accounts() {
        List<Store.Account> all = st.accounts();
        List<String> names = new ArrayList<>();
        Store.Account now = st.current();
        for (Store.Account a : all) names.add((a == now ? "✓ " : "") + (a.name.isEmpty() ? "" : a.name + "\n") + a.key);
        names.add("הוספת חשבון");
        names.add("הגדרות");
        new AlertDialog.Builder(this).setTitle("חשבונות").setItems(names.toArray(new String[0]), (d, i) -> {
            if (i < all.size()) { Prefs.set(this, "account", all.get(i).key); go(Folder.PRIMARY); }
            else if (i == all.size()) MailLink.addAccount(this);
            else startActivity(new Intent(this, SettingsActivity.class));
        }).show();
    }
}
