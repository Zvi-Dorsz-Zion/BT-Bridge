package com.btbridge.mail;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.Html;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** כתיבה: הודעה חדשה, תשובה, העברה או המשך של טיוטה. במראה של ג'ימייל. */
public final class ComposeActivity extends Screen implements MailLink.Listener {
    private static final long MAX = 25L * 1024 * 1024;
    /** הודעה שחזרה מהדואר היוצא, בדרך למסך הזה. */
    private static JSONObject back;

    private Store st;
    private Store.Account acc;
    private JSONObject mail = new JSONObject();
    private final List<JSONObject> files = new ArrayList<>();
    private PeopleField to, cc, bcc;
    private EditText subject, body;
    private LinearLayout ccRow, bccRow, fileBox;
    private View more, quoteDots;
    private ImageView send;
    private TextView from, title;
    private boolean quoteOn, dirty, over, filling;
    /** מה שהיה כתוב כשהמסך נפתח. */
    private String base = "";
    /** המזהה של ההודעה, אחרי שהמסך נבנה. */
    private String key;

    static void again(Context c, JSONObject o) {
        back = o;
        c.startActivity(new Intent(c, ComposeActivity.class).putExtra("back", true));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.window(this, Ui.BG);
        st = Store.get(this);
        String k = getIntent().getStringExtra("acc");
        acc = k == null ? st.current() : st.account(k);
        if (back != null && getIntent().getBooleanExtra("back", false)) acc = st.account(back.optString("acc"));
        if (acc == null) { MailLink.toast(this, "עוד אין חשבון מחובר בגשר מייל"); finish(); return; }
        build();
        filling = true;
        if (b != null && b.getString("mail") != null) { restore(b.getString("mail")); dirty = b.getBoolean("dirty"); }
        else start(getIntent());
        filling = false;
        base = written();
        key = mail.optString("key");
        Drafts.opened(key);
        look();
    }

    @Override protected void onStart() { super.onStart(); MailLink.listen(this, true); if (send != null && acc != null) sendIcon(); }
    @Override protected void onStop() { super.onStop(); MailLink.listen(this, false); }
    @Override protected void onPause() { super.onPause(); keep(); }
    @Override public void onLinkChanged() { sendIcon(); }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (key != null) Drafts.closed(key, isFinishing());
    }

    private boolean changed() { return dirty || !written().equals(base); }

    /** עותק בטלפון של מה שכתוב עכשיו, למקרה שהמסך ייסגר בלי "חזור". כשההודעה הסתיימה, או כשאין מה לשמור, העותק נמחק. */
    private void keep() {
        if (key == null) return;
        if (!over && changed() && !empty()) Drafts.keep(this, collect("draft")); else Drafts.drop(this, key);
    }

    /** בלי חיבור: שעון על כפתור השליחה, כדי לדעת מראש שההודעה תחכה. */
    private void sendIcon() {
        boolean ready = MailLink.ready(acc.key);
        send.setImageResource(ready ? R.drawable.ic_send : R.drawable.ic_schedule_send);
        send.setContentDescription(ready ? "שליחה" : Prefs.autoSend(this) ? "שליחה כשהמחשב יתחבר" : "שמירה בדואר היוצא");
    }

    private String written() { return to.json() + "|" + cc.json() + bcc.json() + "|" + subject.getText() + "|" + body.getText(); }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        if (to == null || over) return;
        b.putBoolean("dirty", changed());
        b.putString("mail", collect("draft").toString());
    }

    // ---------------------------------------------------------------- בנייה

    private void build() {
        LinearLayout root = Ui.col(this), bar = Ui.row(this), form = Ui.col(this);
        bar.addView(Ui.button(this, R.drawable.ic_close, Ui.TEXT, "סגירה", v -> onBackPressed()));
        title = Ui.line(Ui.text(this, "כתיבה", Ui.narrow(this) ? 17 : 20, Ui.TEXT, false));
        bar.addView(title, Ui.margins(Ui.grow(), Ui.dp(this, 6), 0, 0, 0));
        bar.addView(Ui.button(this, R.drawable.ic_attach_file, Ui.TEXT, "צירוף קובץ", v -> pick()));
        send = Ui.flip(Ui.button(this, R.drawable.ic_send, Ui.ACCENT, "שליחה", v -> send()));
        bar.addView(send);
        bar.addView(Ui.button(this, R.drawable.ic_more_vert, Ui.TEXT, "עוד", v -> {
            PopupMenu m = new PopupMenu(this, v);
            m.getMenu().add(0, 1, 0, "שמירת טיוטה");
            m.getMenu().add(0, 2, 0, "מחיקה");
            m.setOnMenuItemClickListener(i -> { if (i.getItemId() == 1) { draft(); finish(); } else discard(); return true; });
            m.show();
        }));
        root.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, Ui.narrow(this) ? 46 : 56)));
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(form);
        root.addView(s, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));

        from = Ui.line(Ui.text(this, "", 15, Ui.TEXT, false));
        from.setPaddingRelative(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        form.addView(field("מאת", from, null));
        from.setOnClickListener(v -> accounts());
        to = new PeopleField(this, this::touched);
        cc = new PeopleField(this, this::touched);
        bcc = new PeopleField(this, this::touched);
        more = Ui.button(this, R.drawable.ic_expand_more, Ui.SUB, "הוספת עותק", v -> { ccRow.setVisibility(View.VISIBLE); bccRow.setVisibility(View.VISIBLE); more.setVisibility(View.GONE); cc.focus(); });
        form.addView(field("אל", to, more));
        ccRow = field("עותק", cc, null);
        bccRow = field("עותק מוסתר", bcc, null);
        ccRow.setVisibility(View.GONE);
        bccRow.setVisibility(View.GONE);
        form.addView(ccRow);
        form.addView(bccRow);
        subject = edit("נושא", 16);
        subject.setSingleLine(true);
        subject.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT);
        int side = Ui.dp(this, Ui.narrow(this) ? 10 : 16);
        form.addView(subject, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, 0, side, 0));
        form.addView(Ui.line(this));
        body = edit("כתוב אימייל", 16);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setMinLines(5);
        body.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams bp = Ui.margins(new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP, 1), side, 0, side, 0);
        form.addView(body, bp);
        ImageView d = Ui.icon(this, R.drawable.ic_more_horiz, Ui.SUB);
        d.setContentDescription("הטקסט המצוטט: הצגה, או השמטה");
        d.setOnClickListener(v -> quote());
        quoteDots = d;
        form.addView(d, Ui.margins(Ui.lp(Ui.dp(this, 40), Ui.dp(this, 18)), side, Ui.dp(this, 6), 0, Ui.dp(this, 10)));
        fileBox = Ui.col(this);
        form.addView(fileBox, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, 0, side, Ui.dp(this, 16)));
        Ui.insets(root);
        setContentView(root);
    }

    private LinearLayout field(String label, View v, View end) {
        LinearLayout c = Ui.col(this), l = Ui.row(this);
        int side = Ui.dp(this, Ui.narrow(this) ? 10 : 16);
        l.setPaddingRelative(side, 0, end == null ? side : side - Ui.dp(this, 8), 0);
        TextView t = Ui.text(this, label, 15, Ui.SUB, false);
        l.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(this, 12), 0));
        t.setMinWidth(Ui.dp(this, 34));
        l.addView(v, Ui.grow());
        if (end != null) l.addView(end);
        l.setOnClickListener(x -> { if (v instanceof PeopleField) ((PeopleField) v).focus(); });
        c.addView(l, Ui.lp(Ui.MATCH, Ui.WRAP));
        c.addView(Ui.line(this));
        return c;
    }

    private EditText edit(String hint, float sp) {
        EditText e = new EditText(this);
        e.setBackground(null);
        e.setHint(hint);
        e.setHintTextColor(Ui.SUB);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(sp);
        e.setPaddingRelative(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        e.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        e.setTextDirection(View.TEXT_DIRECTION_ANY_RTL);
        e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { touched(); }
            @Override public void afterTextChanged(android.text.Editable x) { }
        });
        return e;
    }

    private void touched() { if (send != null && to != null && cc != null && bcc != null) send.setAlpha(to.isEmpty() && cc.isEmpty() && bcc.isEmpty() ? .4f : 1); }

    private void look() {
        from.setText(acc.key);
        sendIcon();
        touched();
        quoteDots.setVisibility(mail.optString("q").isEmpty() ? View.GONE : View.VISIBLE);
        quoteDots.setBackground(Ui.press(Ui.round(quoteOn ? Ui.CHIP : 0, Ui.dp(this, 8)), Ui.dp(this, 8)));
        quoteDots.setAlpha(quoteOn ? 1 : .5f);
        fileBox.removeAllViews();
        for (JSONObject f : files) {
            LinearLayout l = Ui.row(this);
            l.setBackground(Ui.outline(0, Ui.dp(this, 12), Ui.LINE, Ui.dp(this, 1)));
            l.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 4), 0, Ui.dp(this, 4));
            l.addView(Ui.icon(this, RowView.icon(f.optString("n"), f.optString("ty")), RowView.tint(f.optString("n"), f.optString("ty"))), Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
            LinearLayout w = Ui.col(this);
            TextView n = Ui.line(Ui.text(this, f.optString("n"), 14, Ui.TEXT, false));
            n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            w.addView(n, Ui.lp(Ui.MATCH, Ui.WRAP));
            w.addView(Ui.text(this, Ui.size(f.optLong("sz")), 12, Ui.SUB, false), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 2), 0, 0));
            l.addView(w, Ui.margins(Ui.grow(), Ui.dp(this, 10), 0, 0, 0));
            l.addView(Ui.button(this, R.drawable.ic_close, Ui.SUB, "הסרת הקובץ", v -> { files.remove(f); dirty = true; look(); }));
            fileBox.addView(l, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, 0, 0, Ui.dp(this, 8)));
        }
    }

    // ---------------------------------------------------------------- ממה מתחילים

    private void start(Intent i) {
        try {
            mail.put("key", UUID.randomUUID().toString()).put("kind", "new");
            if (back != null && i.getBooleanExtra("back", false)) { JSONObject o = back; back = null; restore(o.toString()); dirty = true; return; }
            if (i.getStringExtra("draft") != null) { openDraft(i.getStringExtra("draft"), i.getStringExtra("th")); return; }
            if (i.getStringExtra("msg") != null) { answer(i); return; }
        } catch (JSONException ignored) { }
        sign();
        Uri u = i.getData();
        if (u != null && "mailto".equals(u.getScheme())) mailto(u.toString());
        if (i.getStringArrayExtra(Intent.EXTRA_EMAIL) != null) for (String s : i.getStringArrayExtra(Intent.EXTRA_EMAIL)) if (s != null) to.add(s, "");
        if (i.getStringExtra(Intent.EXTRA_SUBJECT) != null) subject.setText(i.getStringExtra(Intent.EXTRA_SUBJECT));
        CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (t != null) body.setText(t + body.getText().toString());
        List<Uri> shared = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction()) && i.getParcelableExtra(Intent.EXTRA_STREAM) != null) shared.add(i.getParcelableExtra(Intent.EXTRA_STREAM));
        if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) { List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) shared.addAll(l); }
        for (Uri x : shared) attach(x);
        dirty = !shared.isEmpty() || t != null;
        if (to.isEmpty()) { to.focus(); keyboard(); } else { body.requestFocus(); body.setSelection(0); }
    }

    private void keyboard() { to.postDelayed(() -> { View v = getCurrentFocus(); if (v != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(v, 0); }, 250); }

    private void sign() { String s = Prefs.signature(this).trim(); if (!s.isEmpty()) body.setText("\n\n" + s); }

    private void mailto(String s) {
        String rest = s.substring(7);
        int q = rest.indexOf('?');
        for (String a : (q < 0 ? rest : rest.substring(0, q)).split(",")) to.add(Uri.decode(a), "");
        if (q < 0) return;
        for (String p : rest.substring(q + 1).split("&")) {
            int e = p.indexOf('=');
            if (e < 0) continue;
            String v = Uri.decode(p.substring(e + 1));
            switch (p.substring(0, e).toLowerCase(java.util.Locale.ROOT)) {
                case "subject": subject.setText(v); break;
                case "body": body.setText(v + body.getText()); break;
                case "to": for (String a : v.split(",")) to.add(a, ""); break;
                case "cc": for (String a : v.split(",")) cc.add(a, ""); showCc(); break;
                case "bcc": for (String a : v.split(",")) bcc.add(a, ""); showCc(); break;
            }
        }
    }

    private void showCc() { ccRow.setVisibility(View.VISIBLE); bccRow.setVisibility(View.VISIBLE); more.setVisibility(View.GONE); }

    /** תשובה או העברה של הודעה שכבר נמצאת בטלפון. */
    private void answer(Intent i) throws JSONException {
        JSONObject m = st.message(i.getStringExtra("msg"));
        if (m == null) { MailLink.toast(this, "ההודעה עוד לא ירדה"); over = true; finish(); return; }
        String kind = i.getStringExtra("kind"), s = m.optString("s"), who = m.optString("n").isEmpty() ? m.optString("f") : m.optString("n");
        boolean forward = "forward".equals(kind), mine = m.optString("f").equalsIgnoreCase(acc.key);
        mail.put("kind", forward ? "forward" : "reply").put("th", i.getStringExtra("th")).put("re", m.optString("id")).put("smtp", m.optString("smtp"));
        title.setText(forward ? "העברה" : "תשובה");
        if (!forward) {
            if (mine) to.add(m.optJSONArray("to")); else to.add(m.optString("f"), m.optString("n"));
            if ("all".equals(kind)) {
                for (String k : new String[]{"to", "cc"}) {
                    JSONArray l = m.optJSONArray(k);
                    for (int j = 0; l != null && j < l.length(); j++) {
                        String e = l.optJSONArray(j).optString(0);
                        if (e.equalsIgnoreCase(acc.key) || e.equalsIgnoreCase(m.optString("f")) || mine && k.equals("to")) continue;
                        cc.add(e, l.optJSONArray(j).optString(1));
                    }
                }
                if (!cc.isEmpty()) showCc();
            }
        }
        subject.setText(s.matches(forward ? "(?is)(fwd?|הועבר):.*" : "(?is)(re|השב):.*") ? s : (forward ? "Fwd: " : "Re: ") + s);
        String old = m.optString("h") + m.optString("q");
        if (forward) {
            StringBuilder t = new StringBuilder();
            JSONArray l = m.optJSONArray("to");
            for (int j = 0; l != null && j < l.length(); j++) t.append(j > 0 ? ", " : "").append(l.optJSONArray(j).optString(1).isEmpty() ? l.optJSONArray(j).optString(0) : l.optJSONArray(j).optString(1) + " <" + l.optJSONArray(j).optString(0) + ">");
            mail.put("q", "<br><div class=\"gmail_quote\"><div dir=\"rtl\">---------- הודעה שהועברה ---------<br>מאת: " + Ui.html(m.optString("n") + " <" + m.optString("f") + ">") + "<br>תאריך: " + Ui.whenFull(m.optLong("t"))
                    + "<br>נושא: " + Ui.html(s) + "<br>אל: " + Ui.html(t.toString()) + "<br></div><br>" + old + "</div>");
            JSONArray at = m.optJSONArray("at");
            // הקבצים עוברים מג'ימייל לג'ימייל, בלי לעבור בטלפון
            for (int j = 0; at != null && j < at.length(); j++) files.add(new JSONObject(at.optJSONObject(j).toString()));
        } else mail.put("q", "<br><div class=\"gmail_quote\"><div dir=\"rtl\" class=\"gmail_attr\">בתאריך " + Ui.whenFull(m.optLong("t")) + " מאת " + Ui.html(who) + " &lt;" + Ui.html(m.optString("f")) + "&gt;:<br></div>"
                + "<blockquote class=\"gmail_quote\" style=\"margin:0 0.8ex 0 0;border-right:1px solid #ccc;padding-right:1ex\">" + old + "</blockquote></div>");
        quoteOn = true;
        sign();
        if (forward) to.focus(); else { body.requestFocus(); body.setSelection(0); }
        keyboard();
    }

    /** טיוטה מג'ימייל: מגיעה מהמחשב. */
    private void openDraft(String id, String th) throws JSONException {
        mail.put("did", id).put("dth", th);
        title.setText("טיוטה");
        JSONObject o = new JSONObject().put("acc", acc.key).put("th", th).put("msgs", new JSONArray().put(id));
        AlertDialog wait = new AlertDialog.Builder(this).setMessage("פותח את הטיוטה…").setCancelable(true).setOnCancelListener(d -> { over = true; finish(); }).show();
        MailLink.ask("thread", o, (r, err) -> {
            if (isFinishing()) return;
            wait.dismiss();
            JSONObject m = r == null || r.optJSONArray("items") == null ? null : r.optJSONArray("items").optJSONObject(0);
            if (m == null) { MailLink.toast(this, err == null ? "הטיוטה לא נמצאה" : err); over = true; finish(); return; }
            filling = true;
            to.add(m.optJSONArray("to")); cc.add(m.optJSONArray("cc")); bcc.add(m.optJSONArray("bcc"));
            if (!cc.isEmpty() || !bcc.isEmpty()) showCc();
            subject.setText(m.optString("s"));
            body.setText(plain(m.optString("h")));
            try {
                if (!m.optString("q").isEmpty()) { mail.put("q", m.optString("q")); quoteOn = true; }
                JSONArray at = m.optJSONArray("at");
                for (int j = 0; at != null && j < at.length(); j++) files.add(new JSONObject(at.optJSONObject(j).toString()));
            } catch (JSONException ignored) { }
            filling = false;
            base = written();
            look();
            body.requestFocus();
        });
    }

    @SuppressWarnings("deprecation")
    private static String plain(String html) { return Html.fromHtml(html).toString().replaceAll("\\s+$", ""); }

    private void restore(String s) {
        try {
            mail = new JSONObject(s);
            to.add(mail.optJSONArray("to")); cc.add(mail.optJSONArray("cc")); bcc.add(mail.optJSONArray("bcc"));
            if (!cc.isEmpty() || !bcc.isEmpty()) showCc();
            subject.setText(mail.optString("s"));
            body.setText(mail.optString("text"));
            if (!mail.optString("kept").isEmpty()) { mail.put("q", mail.optString("kept")); quoteOn = mail.optBoolean("quoteOn"); }
            JSONArray f = mail.optJSONArray("files");
            for (int i = 0; f != null && i < f.length(); i++) files.add(f.getJSONObject(i));
            title.setText(mail.optString("kind").equals("reply") ? "תשובה" : mail.optString("kind").equals("forward") ? "העברה" : "כתיבה");
        } catch (JSONException ignored) { }
    }

    // ---------------------------------------------------------------- קבצים

    private void pick() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, 5); } catch (ActivityNotFoundException e) { MailLink.toast(this, "אין אפליקציה לבחירת קבצים"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req != 5 || res != RESULT_OK || d == null) return;
        if (d.getClipData() != null) for (int i = 0; i < d.getClipData().getItemCount(); i++) attach(d.getClipData().getItemAt(i).getUri());
        else if (d.getData() != null) attach(d.getData());
    }

    /** מעתיק את הקובץ אלינו: ההרשאה לקרוא אותו נגמרת עם המסך, והשליחה אולי תחכה. */
    private void attach(Uri u) {
        String type = getContentResolver().getType(u);
        new Thread(() -> {
            String name = "קובץ", err = null;
            JSONObject f = new JSONObject();
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) { if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0); } catch (Exception e) { if (u.getLastPathSegment() != null) name = u.getLastPathSegment(); }
            try (InputStream in = getContentResolver().openInputStream(u)) {
                File d = new File(getFilesDir(), "out");
                d.mkdirs();
                String key = UUID.randomUUID().toString();
                File to = new File(d, key);
                long n = 0;
                try (FileOutputStream o = new FileOutputStream(to)) {
                    byte[] b = new byte[32 * 1024];
                    for (int r; (r = in.read(b)) > 0; ) { n += r; if (n > MAX) break; o.write(b, 0, r); }
                }
                if (n > MAX) { to.delete(); err = "אפשר לצרף עד 25 מ״ב"; }
                f.put("key", key).put("path", to.getPath()).put("n", name).put("ty", Files.type(name, type)).put("sz", n);
            } catch (Exception e) { err = "אין אפשרות לקרוא את הקובץ " + name; }
            String why = err;
            runOnUiThread(() -> {
                if (why != null) { MailLink.toast(this, why); return; }
                if (isFinishing()) return;
                files.add(f);
                dirty = true;
                look();
                keep();
                long all = 0;
                for (JSONObject x : files) all += x.optLong("sz");
                if (all > MAX) MailLink.toast(this, "הקבצים יחד גדולים מ-25 מ״ב, וההודעה לא תישלח");
            });
        }).start();
    }

    // ---------------------------------------------------------------- סיום

    private void quote() {
        new AlertDialog.Builder(this).setMessage(plain(mail.optString("q"))).setPositiveButton(quoteOn ? "השמטת הציטוט" : "צירוף הציטוט", (d, w) -> { quoteOn = !quoteOn; dirty = true; look(); }).setNegativeButton("סגירה", null).show();
    }

    private void accounts() {
        List<Store.Account> all = st.accounts();
        // תשובה יוצאת מהחשבון שאליו הגיעה
        if (all.size() < 2 || !mail.optString("th").isEmpty() || !mail.optString("did").isEmpty()) return;
        String[] n = new String[all.size()];
        for (int i = 0; i < n.length; i++) n[i] = all.get(i).key;
        new AlertDialog.Builder(this).setTitle("מאת").setItems(n, (d, i) -> { acc = all.get(i); look(); }).show();
    }

    /** טקסט פשוט לדף: פסקה לכל שורה, ובכל אחת הכיוון לפי התוכן שלה. */
    private static String html(String s) {
        StringBuilder b = new StringBuilder();
        for (String l : s.split("\n", -1)) b.append("<div dir=\"auto\">").append(l.isEmpty() ? "<br>" : Ui.html(l).replace("  ", " &nbsp;")).append("</div>");
        return b.toString();
    }

    private JSONObject collect(String t) {
        to.take(); cc.take(); bcc.take();
        String text = body.getText().toString();
        try {
            mail.put("t", t).put("acc", acc.key).put("to", to.json()).put("cc", cc.json()).put("bcc", bcc.json()).put("s", subject.getText().toString().trim()).put("text", text)
                    .put("h", html(text)).put("files", new JSONArray(files)).put("quoteOn", quoteOn).put("state", "wait").put("err", "").put("asked", false).put("tries", 0);
            JSONObject o = new JSONObject(mail.toString());
            // הציטוט נשמר בצד גם כשהוא לא נשלח, למקרה שחוזרים לעריכה
            o.put("kept", mail.optString("q"));
            if (!quoteOn) o.put("q", "");
            return o;
        } catch (JSONException e) { return mail; }
    }

    private void send() {
        if (!to.take() | !cc.take() | !bcc.take()) { MailLink.toast(this, "אחת הכתובות לא תקינה"); return; }
        if (to.isEmpty() && cc.isEmpty() && bcc.isEmpty()) { MailLink.toast(this, "צריך להוסיף נמען"); return; }
        if (subject.length() == 0) { new AlertDialog.Builder(this).setMessage("לשלוח בלי נושא?").setPositiveButton("שליחה", (d, w) -> sendNow()).setNegativeButton("ביטול", null).show(); return; }
        sendNow();
    }

    @Override
    public void finish() {
        View v = getCurrentFocus();
        if (v != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(), 0);
        super.finish();
    }

    private void sendNow() {
        JSONObject o = collect("send");
        boolean held = !MailLink.ready(acc.key) && !Prefs.autoSend(this);
        try { o.put("at", System.currentTimeMillis() + MailLink.UNDO).put("state", held ? "held" : "wait"); } catch (JSONException ignored) { }
        over = true;
        st.outAdd(o);
        MailLink.flush();
        // NEW_TASK: כשהגענו משיתוף באפליקציה אחרת, הרשימה נפתחת אצלנו ולא בתוכה
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("sent", o.optString("key")));
        finish();
    }

    private boolean empty() { return to.isEmpty() && cc.isEmpty() && bcc.isEmpty() && subject.length() == 0 && files.isEmpty() && body.getText().toString().trim().equals(Prefs.signature(this).trim()); }

    /** נשמרת בג'ימייל. בלי חיבור: כשהוא יחזור. */
    private void draft() {
        over = true;
        if (empty()) return;
        JSONObject o = collect("draft");
        try { o.put("at", 0); } catch (JSONException ignored) { }
        st.outAdd(o);
        MailLink.flush();
        if (!MailLink.ready()) MailLink.toast(this, "הטיוטה תישמר בג'ימייל כשיהיה חיבור למחשב");
    }

    private void discard() {
        over = true;
        for (JSONObject f : files) if (f.has("path")) new File(f.optString("path")).delete();
        JSONObject r = st.row(acc, mail.optString("dth"));
        if (r != null && !mail.optString("did").isEmpty()) st.act(acc, "trash", "", Collections.singletonList(r), Collections.singletonList(mail.optString("did")));
        finish();
    }

    @Override
    public void onBackPressed() {
        if (!over && changed()) draft();
        over = true;
        super.onBackPressed();
    }
}
