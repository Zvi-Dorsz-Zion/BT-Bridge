package com.btbridge.gemini;

import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.btbridge.link.BridgeState;

/** ההגדרות. */
public final class SettingsActivity extends Screen implements Link.Listener {
    private LinearLayout page;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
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

    @Override protected void onStart() { super.onStart(); Link.listen(this, true); draw(); }
    @Override protected void onStop() { super.onStop(); Link.listen(this, false); }
    @Override public void onLinkChanged() { draw(); }

    private void draw() {
        page.removeAllViews();
        section("חיבור");
        BridgeState b = Link.bridge();
        String p = Link.problem(), fix = Link.fixText();
        row(p == null ? "מחובר" + (Prefs.pcName(this).isEmpty() ? "" : " אל " + Prefs.pcName(this)) : p, fix == null ? b.ready() ? b.wifi ? "בוויפי" : "בבלוטוס" : null : "הקש כאן: " + fix, fix == null ? null : () -> Link.fix(this));
        row("החשבון", "החשבון שמחובר לג'מיני בדפדפן הנפרד שבמחשב. להחלפה: פותחים שם את החלון, יוצאים ומתחברים לחשבון אחר", null);

        section("שאלות");
        toggle("לשלוח לבד כשהמחשב מתחבר", "שאלה שנכתבה בלי חיבור. כשזה כבוי, היא מחכה בשיחה עד שלוחצים עליה", "autoSend", Prefs.autoSend(this));

        section("התראות");
        toggle("כשתשובה מוכנה", "רק כשהשיחה לא על המסך", "notify", Prefs.notifyDone(this));
        toggle("השאלה והתשובה בהתראה", "כשכבוי, ההתראה מציגה רק \"התשובה מוכנה\"", "preview", Prefs.preview(this));
        toggle("להציג גם במחשב", "ליד השעון. אם כל התראות הטלפון כבר מוצגות במחשב, ההתראה לא תופיע שם פעמיים", "onPc", Prefs.onPc(this));

        section("כללי");
        choice("ערכת נושא", new String[]{"לפי הטלפון", "בהיר", "כהה"}, Prefs.theme(this), i -> { Prefs.set(this, "theme", i); recreate(); });
        check("לפעול ברקע", "כדי שתשובה תגיע גם כשהאפליקציה סגורה, כל עוד המחשב מחובר", b.background, on -> Link.setBackground(on));
        row("מחיקת השיחות השמורות בטלפון", "בג'מיני הן נשארות, ויגיעו שוב כשהמחשב מחובר", () -> new AlertDialog.Builder(this).setMessage("למחוק מהטלפון את השיחות השמורות? בג'מיני הן נשארות.")
                .setPositiveButton("מחיקה", (d, w) -> { Store.get(this).clear(); Link.toast(this, "נמחקו מהטלפון"); }).setNegativeButton("ביטול", null).show());

        section("אודות");
        row("גשר ג'מיני", "עובד דרך גשר בלוטוס, עם ג'מיני שמחובר בדפדפן שבמחשב. אינו מוצר של גוגל.\nהתשובות נכתבות על ידי בינה מלאכותית, ועלולות להיות בהן טעויות.\nהסמלים: Material Icons של גוגל (רישיון Apache 2.0).", null);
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
            TextView s = Ui.text(this, sub, 13, Ui.SUB, false);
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
}
