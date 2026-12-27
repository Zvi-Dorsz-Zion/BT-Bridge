package com.btbridge.gemini;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.btbridge.link.BridgeLink;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** המסך היחיד: שיחה, שדה כתיבה, ותפריט צד עם כל השיחות. */
public final class MainActivity extends Screen implements Store.Listener, Link.Listener, TurnView.Taps {
    private static final int FROM_PHONE = 30, FROM_COMPUTER = 31;

    /** השיחה שעל המסך עכשיו, או null כשהאפליקציה לא מוצגת. */
    private static String visible;
    private static int alive;
    /** המסך הזה מיותר, ונסגר מיד. */
    private boolean extra;

    private Store st;
    /** ריק: שיחה חדשה. */
    private String chat = "";
    private Drawer drawer;
    private LinearLayout list, strip, chatRows, files;
    private HorizontalScrollView filesBox;
    private ScrollView scroll;
    private TextView title, stripText, stripFix, hello, older, mode;
    private ImageView send, down;
    private EditText field, find;
    private final List<TurnView> shown = new ArrayList<>();
    private final List<JSONObject> picked = new ArrayList<>();
    private int copying;
    private boolean wasReady, drawing, loading, opened;
    private final Handler h = new Handler(Looper.getMainLooper());

    static boolean isShown(String c) { return visible != null && !visible.isEmpty() && (visible.equals(c) || Store.get(Link.context()).now(visible).equals(c)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // "פתיחה" בסוף התקנה נראית לאנדרואיד אחרת מהקשה על הסמל, והוא מוסיף מסך שני מעל מה שפתוח. נשאר מה שהיה
        extra = b == null && alive > 0 && !isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction());
        if (extra) { finish(); return; }
        alive++;
        st = Store.get(this);
        if (b != null) chat = b.getString("chat", "");
        build();
        go(chat);
        if (b == null) from(getIntent());
    }

    @Override protected void onDestroy() { super.onDestroy(); if (!extra) alive--; }
    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putString("chat", chat); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); from(i); }

    @Override
    protected void onStart() {
        super.onStart();
        if (extra) return;
        visible = chat;
        st.listen(this, true);
        Link.listen(this, true);
        Notifier.cancel(this, chat);
        wasReady = false;
        onLinkChanged();
        onStoreChanged();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (extra) return;
        visible = null;
        st.listen(this, false);
        Link.listen(this, false);
    }

    // אנדרואיד סוגר מסכים בלי לשאול: מה שנכתב נשמר כבר כאן
    @Override protected void onPause() { super.onPause(); if (!extra) st.draft(chat, field.getText().toString()); }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() { if (drawer != null && drawer.isOpen()) drawer.set(false); else super.onBackPressed(); }

    /** מהתראה: שיחה. מ"שתף": טקסט וקבצים לשיחה חדשה. */
    private void from(Intent i) {
        if (i == null) return;
        String c = i.getStringExtra("chat");
        if (c != null) { go(st.now(c)); i.removeExtra("chat"); return; }
        boolean many = Intent.ACTION_SEND_MULTIPLE.equals(i.getAction());
        if (!many && !Intent.ACTION_SEND.equals(i.getAction())) return;
        i.setAction(Intent.ACTION_MAIN); // לא שוב, אם המסך נבנה מחדש
        go("");
        String s = i.getStringExtra(Intent.EXTRA_TEXT);
        if (s != null && !s.trim().isEmpty()) { field.setText(s.trim()); field.setSelection(field.length()); }
        List<Uri> all = new ArrayList<>();
        if (many) { List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) all.addAll(l); }
        else { Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM); if (u != null) all.add(u); }
        attach(all);
    }

    // ---------------------------------------------------------------- בנייה

    private void build() {
        Ui.window(this, Ui.BG);
        boolean small = Ui.narrow(this);
        int side = Ui.dp(this, small ? 8 : 14);
        LinearLayout page = Ui.col(this), bar = Ui.row(this);
        bar.addView(Ui.button(this, R.drawable.ic_menu, Ui.TEXT, "תפריט", v -> openDrawer()));
        title = Ui.line(Ui.text(this, "", small ? 16 : 18, Ui.TEXT, false));
        title.setPaddingRelative(Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
        title.setOnClickListener(v -> { if (!Store.isNew(chat)) options(chat); });
        bar.addView(title, Ui.grow());
        bar.addView(Ui.button(this, R.drawable.ic_edit, Ui.TEXT, "שיחה חדשה", v -> go("")));
        page.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, small ? 46 : 56)));

        strip = Ui.row(this);
        strip.setBackground(Ui.round(Ui.PANEL, Ui.dp(this, 12)));
        strip.setPaddingRelative(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4));
        strip.setMinimumHeight(Ui.dp(this, 40));
        stripText = Ui.text(this, "", 13, Ui.TEXT, false);
        stripFix = Ui.text(this, "", 14, Ui.ACCENT, true);
        stripFix.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        stripFix.setBackground(Ui.press(null, Ui.dp(this, 16)));
        stripFix.setOnClickListener(v -> Link.fix(this));
        strip.addView(stripText, Ui.grow());
        strip.addView(stripFix);
        page.addView(strip, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, 0, side, Ui.dp(this, 4)));

        FrameLayout body = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout in = Ui.col(this);
        older = Ui.text(this, "", 14, Ui.ACCENT, false);
        older.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        older.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        older.setOnClickListener(v -> loadOlder());
        in.addView(older, Ui.lp(Ui.MATCH, Ui.WRAP));
        list = Ui.col(this);
        in.addView(list, Ui.lp(Ui.MATCH, Ui.WRAP));
        scroll.addView(in);
        body.addView(scroll, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        hello = Ui.text(this, "שלום, במה אפשר לעזור?", small ? 21 : 27, Ui.ACCENT, false);
        hello.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        hello.setPadding(side * 2, 0, side * 2, 0);
        body.addView(hello, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER));
        int ds = Ui.dp(this, 40);
        down = Ui.button(this, R.drawable.ic_down, Ui.TEXT, "לסוף השיחה", v -> scroll.smoothScrollTo(0, in.getHeight()));
        down.setBackground(Ui.press(Ui.outline(Ui.BG, ds / 2f, Ui.LINE, Ui.dp(this, 1)), ds / 2f));
        down.setVisibility(View.GONE);
        FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(ds, ds, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dp.bottomMargin = Ui.dp(this, 8);
        body.addView(down, dp);
        scroll.getViewTreeObserver().addOnScrollChangedListener(this::moved);
        // הגובה משתנה כשהמקלדת נפתחת
        scroll.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, k) -> { if (d - b != k - f) h.post(() -> { room(); moved(); }); });
        page.addView(body, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        page.addView(composer(small), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 4), side, Ui.dp(this, small ? 6 : 10)));

        drawer = new Drawer(this, page);
        drawer.panel.addView(menu(small));
        drawFiles();
        FrameLayout root = new FrameLayout(this);
        root.addView(drawer, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        Ui.insets(root);
        setContentView(root);
    }

    private View composer(boolean small) {
        LinearLayout box = Ui.col(this), row = Ui.row(this);
        box.setBackground(Ui.round(Ui.FIELD, Ui.dp(this, small ? 20 : 26)));
        filesBox = new HorizontalScrollView(this);
        filesBox.setHorizontalScrollBarEnabled(false);
        files = Ui.row(this);
        files.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), 0);
        filesBox.addView(files);
        box.addView(filesBox, Ui.lp(Ui.MATCH, Ui.WRAP));
        field = new EditText(this);
        field.setBackground(null);
        field.setHint("כתוב שאלה");
        field.setHintTextColor(Ui.SUB);
        field.setTextColor(Ui.TEXT);
        field.setTextSize(small ? 15 : 16.5f);
        field.setMaxLines(small ? 4 : 7);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        field.setTextDirection(View.TEXT_DIRECTION_ANY_RTL);
        field.setPaddingRelative(Ui.dp(this, 18), Ui.dp(this, small ? 10 : 14), Ui.dp(this, 18), Ui.dp(this, 2));
        field.setOnFocusChangeListener((v, on) -> { if (on) Link.warm(); });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { if (c > b) Link.warm(); drawSend(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        box.addView(field, Ui.lp(Ui.MATCH, Ui.WRAP));
        row.addView(Ui.button(this, R.drawable.ic_add, Ui.TEXT, "צירוף קובץ", v -> pick()));
        mode = Ui.line(Ui.text(this, "", 13.5f, Ui.SUB, false));
        mode.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        mode.setBackground(Ui.press(null, Ui.dp(this, 16)));
        mode.setContentDescription("בחירת מודל");
        mode.setOnClickListener(v -> modes());
        // המקום הפנוי לפני שם המודל, כדי שיהיה ליד כפתור השליחה
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        mode.setMaxWidth(Ui.dp(this, small ? 100 : 200));
        row.addView(mode, Ui.lp(Ui.WRAP, Ui.WRAP));
        int s = Ui.dp(this, small ? 34 : 40);
        send = Ui.button(this, R.drawable.ic_up, Ui.ON_ACCENT, "שליחה", v -> sendOrStop());
        send.setLayoutParams(Ui.margins(Ui.lp(s, s), Ui.dp(this, 4), 0, Ui.dp(this, small ? 6 : 8), 0));
        row.addView(send);
        box.addView(row, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), Ui.dp(this, 4), 0, 0, Ui.dp(this, small ? 4 : 6)));
        return box;
    }

    // ---------------------------------------------------------------- תפריט הצד

    private View menu(boolean small) {
        LinearLayout m = Ui.col(this), bar = Ui.row(this);
        int side = Ui.dp(this, small ? 8 : 12);
        m.setPaddingRelative(side, Ui.dp(this, 10), side, Ui.dp(this, 20));
        bar.setBackground(Ui.round(Ui.FIELD, Ui.dp(this, 22)));
        bar.addView(Ui.icon(this, R.drawable.ic_search, Ui.SUB), Ui.margins(Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)), Ui.dp(this, 12), 0, 0, 0));
        find = new EditText(this);
        find.setBackground(null);
        find.setHint("חיפוש בשמות השיחות");
        find.setHintTextColor(Ui.SUB);
        find.setTextColor(Ui.TEXT);
        find.setTextSize(small ? 14 : 15);
        find.setSingleLine(true);
        find.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        find.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { drawChats(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        bar.addView(find, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
        m.addView(bar, Ui.lp(Ui.MATCH, Ui.WRAP));
        m.addView(entry(R.drawable.ic_edit, "שיחה חדשה", false, v -> { drawer.set(false); go(""); }), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 8), 0, 0));
        m.addView(entry(R.drawable.ic_settings, "הגדרות", false, v -> { drawer.set(false); startActivity(new Intent(this, SettingsActivity.class)); }));
        TextView t = Ui.text(this, "שיחות", 13, Ui.SUB, true);
        m.addView(t, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 6)));
        chatRows = Ui.col(this);
        m.addView(chatRows, Ui.lp(Ui.MATCH, Ui.WRAP));
        return m;
    }

    private LinearLayout entry(int icon, String s, boolean on, View.OnClickListener click) {
        LinearLayout l = Ui.row(this);
        l.setMinimumHeight(Ui.dp(this, 46));
        l.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        l.setBackground(Ui.press(on ? Ui.round(Ui.PICK, Ui.dp(this, 23)) : null, Ui.dp(this, 23)));
        if (icon != 0) l.addView(Ui.icon(this, icon, on ? Ui.ON_PICK : Ui.SUB), Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 12), 0));
        l.addView(Ui.line(Ui.text(this, s.replace('\n', ' '), 15, on ? Ui.ON_PICK : Ui.TEXT, false)), Ui.grow());
        l.setOnClickListener(click);
        return l;
    }

    private void openDrawer() {
        hideKeys();
        drawChats();
        drawer.set(true);
        if (Link.ready()) Link.list(false, (a, err) -> { });
    }

    private void drawChats() {
        if (chatRows == null) return;
        chatRows.removeAllViews();
        String q = find.getText().toString().trim().toLowerCase();
        int n = 0;
        for (JSONObject x : st.chats()) {
            String c = x.optString("c"), s = x.optString("s");
            if (!q.isEmpty() && !s.toLowerCase().contains(q)) continue;
            // אלפי שורות היו מאיטות את הפתיחה. החיפוש עובר על כולן
            if (++n > 300) break;
            LinearLayout l = entry(0, s.isEmpty() ? "שיחה" : s, c.equals(chat), v -> { drawer.set(false); go(c); });
            l.setOnLongClickListener(v -> { if (!Store.isNew(c)) options(c); return true; });
            chatRows.addView(l);
        }
        String more = st.more("");
        if (n == 0) chatRows.addView(Ui.text(this, q.isEmpty() ? "אין עדיין שיחות" : "לא נמצא. החיפוש הוא רק בשיחות שכבר נטענו לכאן", 14, Ui.SUB, false), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8)));
        if (more != null && !more.isEmpty() && Link.ready()) {
            LinearLayout l = entry(R.drawable.ic_expand_more, "עוד שיחות", false, null);
            l.setOnClickListener(v -> { l.setEnabled(false); l.setAlpha(.5f); Link.list(true, (a, err) -> { if (err != null) { Link.toast(this, err); drawChats(); } }); });
            chatRows.addView(l);
        }
    }

    private void options(String c) {
        new AlertDialog.Builder(this).setTitle(st.title(c)).setItems(new String[]{"שינוי שם", "מחיקה"}, (d, i) -> { if (i == 0) rename(c); else delete(c); }).show();
    }

    private void rename(String c) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(st.title(c));
        e.setSelectAllOnFocus(true);
        e.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        box.addView(e);
        new AlertDialog.Builder(this).setTitle("שינוי שם").setView(box).setPositiveButton("שמירה", (d, w) -> {
            String s = e.getText().toString().trim();
            if (s.isEmpty()) return;
            try { Link.ask("name", new JSONObject().put("c", c).put("s", s), (a, err) -> { if (err == null) st.rename(c, s); else Link.toast(this, "השם לא השתנה: " + err); }); } catch (JSONException ignored) { }
        }).setNegativeButton("ביטול", null).show();
    }

    private void delete(String c) {
        new AlertDialog.Builder(this).setTitle("למחוק את השיחה?").setMessage("היא תימחק גם מג'מיני, בכל המכשירים. אי אפשר לבטל.").setPositiveButton("מחיקה", (d, w) -> {
            try {
                Link.ask("del", new JSONObject().put("c", c), (a, err) -> {
                    if (err != null) { Link.toast(this, "השיחה לא נמחקה: " + err); return; }
                    if (chat.equals(c)) { field.setText(""); go(""); }
                    st.remove(c);
                });
            } catch (JSONException ignored) { }
        }).setNegativeButton("ביטול", null).show();
    }

    // ---------------------------------------------------------------- השיחה

    private void go(String c) {
        // בפעם הראשונה עוד אין מה לשמור, והשדה הריק היה מוחק את הטיוטה
        if (opened) st.draft(chat, field.getText().toString());
        opened = true;
        chat = c;
        if (visible != null) visible = c;
        shown.clear();
        list.removeAllViews();
        String d = st.draft(c);
        field.setText(d);
        field.setSelection(d.length());
        Notifier.cancel(this, c);
        drawNow();
        toEnd();
        // לפני שהמסך מוצג אין צורך: onStart מביא הכול
        if (visible != null) refresh();
    }

    /** מביא מה שהשתנה בשיחה. מה ששמור כבר מוצג. */
    private void refresh() {
        String c = chat;
        if (Store.isNew(c) || !Link.ready()) return;
        boolean empty = shown.isEmpty();
        loading = true;
        drawOlder();
        Link.chat(c, false, (a, err) -> {
            loading = false;
            if (!chat.equals(c) || isFinishing()) return;
            if (err != null && empty) Link.toast(this, err);
            drawNow();
            if (empty) toEnd();
        });
    }

    private void loadOlder() {
        if (loading) return;
        String c = chat;
        loading = true;
        drawOlder();
        Link.chat(c, true, (a, err) -> {
            loading = false;
            if (!chat.equals(c) || isFinishing()) return;
            if (err != null) Link.toast(this, err);
            // מה שעל המסך נשאר במקומו, והישן נוסף מעליו
            int fromEnd = list.getHeight() - scroll.getScrollY();
            drawNow();
            list.post(() -> scroll.scrollTo(0, Math.max(0, list.getHeight() - fromEnd)));
        });
    }

    private void drawOlder() {
        String more = st.more(chat);
        boolean can = !Store.isNew(chat) && more != null && !more.isEmpty() && Link.ready();
        // רענון של שיחה שכבר מוצגת לא מזיז אותה
        older.setVisibility(loading && !Store.isNew(chat) && shown.isEmpty() || can ? View.VISIBLE : View.GONE);
        older.setText(loading ? "טוען…" : "שאלות קודמות");
        older.setEnabled(!loading);
    }

    @Override
    public void onStoreChanged() {
        if (drawing) return;
        drawing = true;
        // כמה שינויים ביחד מצוירים פעם אחת
        h.postDelayed(() -> { drawing = false; if (!isFinishing()) { drawNow(); if (drawer.isOpen()) drawChats(); } }, 40);
    }

    private void drawNow() {
        String now = st.now(chat);
        if (!now.equals(chat)) { chat = now; if (visible != null) visible = now; }
        List<JSONObject> done = st.turns(chat), out = chat.isEmpty() ? new ArrayList<>() : st.outOf(chat);
        int all = done.size() + out.size();
        int same = 0;
        while (same < all && same < shown.size() && shown.get(same).id.equals(idAt(done, out, same))) same++;
        // התשובה הושלמה: אותה שאלה קיבלה מזהה קבוע. מה שמעליה לא זז
        for (int i = shown.size() - 1; i >= same; i--) { list.removeViewAt(i); shown.remove(i); }
        for (int i = same; i < all; i++) { TurnView v = new TurnView(this, idAt(done, out, i), this); shown.add(v); list.addView(v, Ui.lp(Ui.MATCH, Ui.WRAP)); }
        for (int i = 0; i < all; i++) if (i < done.size()) shown.get(i).done(done.get(i), i == all - 1); else shown.get(i).pending(out.get(i - done.size()));
        String t = chat.isEmpty() ? "" : st.title(chat);
        title.setText(t.isEmpty() ? "גשר ג'מיני" : t.replace('\n', ' '));
        hello.setVisibility(all == 0 && chat.isEmpty() ? View.VISIBLE : View.GONE);
        room();
        drawOlder();
        drawSend();
    }

    private static String idAt(List<JSONObject> done, List<JSONObject> out, int i) { return i < done.size() ? done.get(i).optString("id") : out.get(i - done.size()).optString("key"); }

    /** לשאלה האחרונה יש תמיד גובה של מסך, ולכן היא יכולה לעלות לראשו, והתשובה נכתבת מתחתיה בלי שהטקסט יזוז. */
    private void room() {
        for (int i = 0; i < shown.size(); i++) shown.get(i).setMinimumHeight(i == shown.size() - 1 ? scroll.getHeight() : 0);
    }

    /** השאלה האחרונה בראש המסך. */
    private void toEnd() {
        list.post(() -> {
            room();
            list.post(() -> { if (!shown.isEmpty()) scroll.scrollTo(0, list.getTop() + shown.get(shown.size() - 1).getTop()); });
        });
    }

    private void moved() {
        View in = scroll.getChildAt(0);
        if (in == null || shown.isEmpty()) { down.setVisibility(View.GONE); return; }
        // לפי סוף התוכן, ולא לפי המקום הריק שמתחתיו
        TurnView last = shown.get(shown.size() - 1);
        int end = 0;
        for (int i = 0; i < last.getChildCount(); i++) if (last.getChildAt(i).getVisibility() == View.VISIBLE) end = Math.max(end, last.getChildAt(i).getBottom());
        end += list.getTop() + last.getTop();
        down.setVisibility(end > scroll.getScrollY() + scroll.getHeight() + Ui.dp(this, 60) ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------- החיבור

    @Override
    public void onLinkChanged() {
        String p = Link.problem(), fix = Link.fixText();
        strip.setVisibility(p == null ? View.GONE : View.VISIBLE);
        stripText.setText(p == null ? "" : p);
        stripFix.setText(fix == null ? "" : fix);
        stripFix.setVisibility(fix == null ? View.GONE : View.VISIBLE);
        boolean now = Link.ready();
        if (now && !wasReady) {
            Link.list(false, (a, err) -> { });
            refresh();
            if (field.hasFocus() && field.length() > 0) Link.warm();
        }
        wasReady = now;
        drawOlder();
        // "תישלח כשהמחשב יתחבר" תלוי במצב
        onStoreChanged();
    }

    // ---------------------------------------------------------------- כתיבה

    /** השאלה שג'מיני עונה עליה עכשיו בשיחה הזו, או null. */
    private JSONObject busy() {
        if (!chat.isEmpty()) for (JSONObject x : st.outOf(chat)) if (x.optString("state").equals("sending")) return x;
        return null;
    }

    private void drawSend() {
        if (send == null) return;
        boolean text = field.getText().toString().trim().length() > 0, stop = !text && busy() != null, on = text && copying == 0 || stop;
        send.setImageResource(stop ? R.drawable.ic_stop : R.drawable.ic_up);
        send.setContentDescription(stop ? "עצירה" : "שליחה");
        send.setColorFilter(on ? Ui.ON_ACCENT : Ui.SUB, android.graphics.PorterDuff.Mode.SRC_IN);
        float r = send.getLayoutParams().width / 2f;
        send.setBackground(Ui.press(Ui.round(on ? Ui.ACCENT : Ui.CHIP, r), r));
        String m = Prefs.modeName(this);
        mode.setText(m.isEmpty() ? "מודל" : m);
    }

    private void sendOrStop() {
        String q = field.getText().toString().trim();
        if (q.isEmpty()) {
            JSONObject x = busy();
            if (x != null) Link.stop(x);
            else if (!picked.isEmpty()) Link.toast(this, "כתוב גם שאלה על הקובץ");
            return;
        }
        if (copying > 0) { Link.toast(this, "הקובץ עוד מצורף. נסה שוב בעוד רגע"); return; }
        ask(q);
        field.setText("");
        hideKeys();
    }

    private void ask(String q) {
        JSONObject x = st.ask(chat, q, new JSONArray(picked), Prefs.mode(this), Link.ready() || Prefs.autoSend(this));
        st.draft(chat, "");
        picked.clear();
        drawFiles();
        chat = x.optString("c");
        if (visible != null) visible = chat;
        Link.flush();
        drawNow();
        toEnd();
        if (Build.VERSION.SDK_INT >= 33 && Prefs.notifyDone(this) && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    @Override public void onNext(String question) { ask(question); }

    @Override
    public void onShare(String text) {
        try { startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)); } catch (ActivityNotFoundException e) { Link.toast(this, "אין אפליקציה לשיתוף"); }
    }

    @Override
    public void onPending(JSONObject x) {
        boolean waits = x.optString("state").equals("wait");
        String[] all = waits ? new String[]{"ביטול ועריכה", "מחיקה"} : new String[]{"שליחה", "ביטול ועריכה", "מחיקה"};
        new AlertDialog.Builder(this).setItems(all, (d, i) -> {
            String s = x.optString("state");
            // בינתיים אולי כבר נשלחה
            if (s.equals("sending") || !st.outAll().contains(x)) return;
            int what = waits ? i + 1 : i;
            if (what == 0) {
                // אולי מה שהפריע הוא המודל שנבחר אז
                try { x.put("mode", Prefs.mode(this)).put("tries", 0); } catch (JSONException ignored) { }
                st.set(x, "wait", "");
                Link.flush();
                return;
            }
            if (what == 1) {
                String had = field.getText().toString().trim();
                field.setText(had.isEmpty() ? x.optString("q") : had + "\n" + x.optString("q"));
                field.setSelection(field.length());
                // הקבצים חוזרים לשדה, ולכן לא נמחקים יחד עם השאלה
                JSONArray f = x.optJSONArray("files");
                for (int k = 0; f != null && k < f.length(); k++) picked.add(f.optJSONObject(k));
                try { x.put("files", new JSONArray()); } catch (JSONException ignored) { }
                drawFiles();
            }
            st.drop(x);
            if (Store.isNew(chat) && st.outOf(chat).isEmpty()) chat = "";
            if (visible != null) visible = chat;
        }).show();
    }

    private void hideKeys() {
        InputMethodManager m = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    // ---------------------------------------------------------------- מודל

    private void modes() {
        if (!Link.ready()) { Link.toast(this, "בחירת מודל אפשרית רק כשהמחשב מחובר"); return; }
        AlertDialog wait = new AlertDialog.Builder(this).setMessage("מביא את רשימת המודלים…").setNegativeButton("ביטול", null).show();
        Link.ask("modes", new JSONObject(), (a, err) -> {
            if (!wait.isShowing() || isFinishing()) return;
            wait.dismiss();
            if (err != null) { Link.toast(this, err); return; }
            JSONArray l = a.optJSONArray("items");
            int n = l == null ? 0 : l.length(), now = 0;
            String[] all = new String[n + 1];
            all[0] = "לפי מה שנבחר בג'מיני";
            for (int i = 0; i < n; i++) {
                JSONObject x = l.optJSONObject(i);
                all[i + 1] = x.optString("n") + (x.optString("d").isEmpty() ? "" : "\n" + x.optString("d"));
                if (x.optString("k").equals(Prefs.mode(this))) now = i + 1;
            }
            new AlertDialog.Builder(this).setTitle("מודל").setSingleChoiceItems(all, now, (d, i) -> {
                JSONObject x = i == 0 ? null : l.optJSONObject(i - 1);
                Prefs.set(this, "mode", x == null ? "" : x.optString("k"));
                Prefs.set(this, "modeName", x == null ? "" : x.optString("n"));
                d.dismiss();
                drawSend();
            }).setNegativeButton("ביטול", null).show();
        });
    }

    // ---------------------------------------------------------------- קבצים

    private void pick() {
        new AlertDialog.Builder(this).setTitle("צירוף").setItems(new String[]{"קובץ או תמונה מהטלפון", "קובץ מהמחשב"}, (d, i) -> {
            try {
                if (i == 0) startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), FROM_PHONE);
                else startActivityForResult(Link.computerFiles(), FROM_COMPUTER);
            } catch (ActivityNotFoundException e) { Link.toast(this, i == 0 ? "אין בטלפון אפליקציה לבחירת קבצים" : "צריך לעדכן את גשר בלוטוס בטלפון"); }
        }).show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (extra || result != Activity.RESULT_OK || data == null) return;
        if (request == FROM_COMPUTER) attach(BridgeLink.pickedFiles(data));
        else if (request == FROM_PHONE) {
            List<Uri> all = new ArrayList<>();
            for (int i = 0; data.getClipData() != null && i < data.getClipData().getItemCount(); i++) all.add(data.getClipData().getItemAt(i).getUri());
            if (all.isEmpty() && data.getData() != null) all.add(data.getData());
            attach(all);
        }
    }

    private void attach(List<Uri> all) {
        if (all.isEmpty()) return;
        if (picked.size() + copying + all.size() > Picked.MOST) { Link.toast(this, "אפשר לצרף עד " + Picked.MOST + " קבצים"); return; }
        copying += all.size();
        drawFiles();
        new Thread(() -> {
            for (Uri u : all) {
                JSONObject f = null;
                String err = null;
                try { f = Picked.copy(this, u); } catch (IOException | RuntimeException e) { err = e.getMessage(); }
                JSONObject got = f;
                String why = err;
                h.post(() -> {
                    copying--;
                    if (got != null) picked.add(got); else Link.toast(this, "הקובץ לא צורף: " + why);
                    drawFiles();
                });
            }
        }).start();
    }

    private void drawFiles() {
        files.removeAllViews();
        for (JSONObject f : picked) {
            LinearLayout l = TurnView.file(this, f.optString("n"), f.optString("ty"));
            ImageView x = Ui.icon(this, R.drawable.ic_close, Ui.SUB);
            x.setContentDescription("הסרת הקובץ");
            int s = Ui.dp(this, 28);
            x.setOnClickListener(v -> { picked.remove(f); Picked.delete(new JSONArray().put(f)); drawFiles(); });
            l.addView(x, Ui.margins(Ui.lp(s, s), Ui.dp(this, 4), 0, 0, 0));
            files.addView(l, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 6), 0));
        }
        if (copying > 0) files.addView(Ui.text(this, "מצרף…", 13.5f, Ui.SUB, false));
        filesBox.setVisibility(picked.isEmpty() && copying == 0 ? View.GONE : View.VISIBLE);
        drawSend();
    }
}
