package com.btbridge.mail;

import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;

import com.btbridge.link.BridgeState;

import org.json.JSONObject;

/** ההגדרות. */
public final class SettingsActivity extends Screen implements MailLink.Listener, Store.Listener {
    private LinearLayout page;
    private int accounts;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.window(this, Ui.BG);
        LinearLayout root = Ui.col(this), bar = Ui.row(this);
        bar.addView(Ui.flip(Ui.button(this, R.drawable.ic_arrow_back, Ui.TEXT, "חזרה", v -> finish())));
        bar.addView(Ui.text(this, "הגדרות", 20, Ui.TEXT, false), Ui.margins(Ui.grow(), Ui.dp(this, 8), 0, 0, 0));
        root.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, Ui.narrow(this) ? 46 : 56)));
        ScrollView s = new ScrollView(this);
        page = Ui.col(this);
        page.setPaddingRelative(0, 0, 0, Ui.dp(this, 24));
        s.addView(page);
        root.addView(s, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        Ui.insets(root);
        setContentView(root);
    }

    @Override protected void onStart() { super.onStart(); MailLink.listen(this, true); Store.get(this).listen(this, true); draw(); }
    @Override protected void onStop() { super.onStop(); MailLink.listen(this, false); Store.get(this).listen(this, false); }
    @Override public void onLinkChanged() { draw(); }
    @Override public void onMailChanged() { if (Store.get(this).accounts().size() != accounts) draw(); }

    private void draw() {
        accounts = Store.get(this).accounts().size();
        page.removeAllViews();
        section("חיבור");
        BridgeState b = MailLink.bridge();
        String p = MailLink.problem(), fix = MailLink.fixText();
        row(p == null ? "מחובר" + (Prefs.pcName(this).isEmpty() ? "" : " אל " + Prefs.pcName(this)) : p, fix == null ? b.ready() ? b.wifi ? "בוויפי" : "בבלוטוס" : null : "הקש כאן: " + fix, fix == null ? null : () -> MailLink.fix(this));

        section("חשבונות");
        for (Store.Account a : Store.get(this).accounts())
            row(a.key, a.name.isEmpty() ? null : a.name, () -> new AlertDialog.Builder(this).setTitle(a.key).setMessage("להסיר את החשבון מהאפליקציה? הדואר נשאר בג'ימייל, והדפדפן שבמחשב נשאר מחובר אליו.")
                    .setPositiveButton("הסרה", (d, w) -> { if (!MailLink.removeAccount(a.index)) MailLink.toast(this, "אין חיבור למחשב"); }).setNegativeButton("ביטול", null).show());
        for (int i = 0; i < MailLink.self.pending.length(); i++) {
            JSONObject x = MailLink.self.pending.optJSONObject(i);
            if (x.optInt("i") == 0) continue;
            row("חשבון נוסף", x.optString("st") + ". הקש כדי להסיר", () -> MailLink.removeAccount(x.optInt("i")));
        }
        row("הוספת חשבון", "ההתחברות נעשית בדפדפן שבמחשב", () -> MailLink.addAccount(this));

        section("התראות");
        int w = Prefs.notifyWhat(this);
        choice("על מה להתריע", new String[]{"רק \"ראשי\"", "כל הדואר הנכנס", "בלי התראות"}, Math.max(1, w) - 1, i -> Prefs.set(this, "notifyWhat", i + 1));
        toggle("צליל", null, "sound", Prefs.sound(this));
        toggle("רטט", null, "vibrate", Prefs.vibrate(this));
        toggle("השולח והנושא בהתראה", "כשכבוי, ההתראה מציגה רק \"הודעה חדשה\"", "preview", Prefs.preview(this));
        toggle("להציג גם במחשב", "ליד השעון, ואפשר לענות משם. אם כל התראות הטלפון כבר מוצגות במחשב, ההתראה לא תופיע שם פעמיים.", "onPc", Prefs.onPc(this));

        section("קריאה");
        toggle("סימון כנקרא גם בג'ימייל", "כשפותחים הודעה כאן, היא מסומנת כנקראה בכל המכשירים. כשכבוי, היא מסומנת רק כאן", "syncRead", Prefs.syncRead(this));
        choice("תמונות שבתוך ההודעות", new String[]{"אוטומטי בוויפי, ובבלוטוס בלחיצה", "תמיד אוטומטי", "רק בלחיצה"}, Prefs.images(this), i -> Prefs.set(this, "images", i));
        choice("החלקה לצד ברשימה", new String[]{"ארכיון", "מחיקה"}, Prefs.swipeDeletes(this) ? 1 : 0, i -> Prefs.set(this, "swipeDeletes", i == 1));

        section("כתיבה");
        toggle("לשלוח לבד כשהמחשב מתחבר", "הודעה שנכתבה בלי חיבור. כשזה כבוי, היא מחכה ב\"דואר יוצא\" עד שלוחצים עליה ובוחרים לשלוח", "autoSend", Prefs.autoSend(this));
        row("חתימה", Prefs.signature(this).isEmpty() ? "אין" : Prefs.signature(this), this::signature);

        section("כללי");
        choice("ערכת נושא", new String[]{"לפי הטלפון", "בהיר", "כהה"}, Prefs.theme(this), i -> { Prefs.set(this, "theme", i); recreate(); });
        boolean bg = b.background;
        check("לפעול ברקע", "כדי לקבל התראות גם כשהאפליקציה סגורה, כל עוד המחשב מחובר", bg, on -> MailLink.setBackground(on));

        section("אודות");
        row("גשר מייל", "עובד דרך גשר בלוטוס, עם ג'ימייל שמחובר בדפדפן שבמחשב. אינו מוצר של גוגל.\nפענוח התשובות של ג'ימייל נלמד מ-gmail.js מאת Kartik Talwar (רישיון MIT). הסמלים: Material Icons של גוגל (רישיון Apache 2.0).", null);
    }

    private interface Pick { void at(int i); }
    private interface On { void set(boolean on); }

    private void section(String s) {
        int side = Ui.dp(this, Ui.narrow(this) ? 12 : 20);
        page.addView(Ui.text(this, s, 14, Ui.ACCENT, true), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), side, Ui.dp(this, 20), side, Ui.dp(this, 6)));
    }

    private LinearLayout row(String t, String sub, Runnable run) {
        int side = Ui.dp(this, Ui.narrow(this) ? 12 : 20);
        LinearLayout l = Ui.row(this), w = Ui.col(this);
        l.setPaddingRelative(side, Ui.dp(this, 10), side, Ui.dp(this, 10));
        l.setMinimumHeight(Ui.dp(this, 52));
        w.addView(Ui.text(this, t, 16, Ui.TEXT, false), Ui.lp(Ui.MATCH, Ui.WRAP));
        if (sub != null) {
            android.widget.TextView s = Ui.text(this, sub, 13, Ui.SUB, false);
            s.setLineSpacing(0, 1.15f);
            w.addView(s, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(this, 3), 0, 0));
        }
        l.addView(w, Ui.grow());
        if (run != null) { l.setBackground(Ui.press(null, 0)); l.setOnClickListener(v -> run.run()); }
        page.addView(l, Ui.lp(Ui.MATCH, Ui.WRAP));
        return l;
    }

    private void check(String t, String sub, boolean on, On f) {
        Switch s = new Switch(this);
        s.setChecked(on);
        s.setClickable(false);
        s.setFocusable(false);
        LinearLayout l = row(t, sub, () -> { s.setChecked(!s.isChecked()); f.set(s.isChecked()); });
        l.addView(s, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(this, 10), 0, 0, 0));
    }

    private void toggle(String t, String sub, String key, boolean on) { check(t, sub, on, v -> Prefs.set(this, key, v)); }

    private void choice(String t, String[] all, int now, Pick f) {
        row(t, all[now], () -> new AlertDialog.Builder(this).setTitle(t).setSingleChoiceItems(all, now, (d, i) -> { f.at(i); d.dismiss(); draw(); }).setNegativeButton("ביטול", null).show());
    }

    private void signature() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        e.setText(Prefs.signature(this));
        e.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        new AlertDialog.Builder(this).setTitle("חתימה").setView(e).setPositiveButton("שמירה", (d, w) -> { Prefs.set(this, "signature", e.getText().toString()); draw(); }).setNegativeButton("ביטול", null).show();
    }
}
