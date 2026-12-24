// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.btbridge.link.BridgeState;

import org.json.JSONArray;
import org.json.JSONObject;

/** ההגדרות: התראות, גוגל צ'אט, תצוגה, חיבור למחשב ואחסון. */
public final class SettingsActivity extends Activity implements ChatLink.Listener {
    private boolean createdDark;
    private LinearLayout body;
    private TextView linkTitle, linkSub, googleSub;
    private View linkDot;
    /** "אשר" או "התחבר", רק כשזה מה שחסר. */
    private View fixRow;
    /** איך נראו החשבונות כשהמסך נבנה, כדי לבנות אותו שוב רק כשמשהו השתנה. */
    private String built = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Th.load(this);
        createdDark = Th.dark;
        Th.window(this);
        LinearLayout root = Th.col(this);
        root.setBackgroundColor(Th.BG);
        LinearLayout bar = Th.row(this);
        bar.setPadding(Th.dp(this, 4), Th.dp(this, 4), Th.dp(this, 4), Th.dp(this, 4));
        bar.setMinimumHeight(Th.dp(this, 64));
        bar.addView(Th.iconButton(this, Glyph.BACK, Th.TEXT, v -> finish()));
        TextView title = Th.text(this, "הגדרות", 22, Th.TEXT, false);
        title.setPadding(Th.dp(this, 8), 0, Th.dp(this, 8), 0);
        bar.addView(title, Th.lp(0, -2, 1));
        root.addView(bar);
        ScrollView sv = new ScrollView(this);
        body = Th.col(this);
        body.setPadding(0, 0, 0, Th.dp(this, 24));
        sv.addView(body);
        root.addView(sv, Th.lp(-1, 0, 1));
        setContentView(root);
        build();
    }

    private void build() {
        body.removeAllViews();

        section("שמורים");
        int ns = Saved.list(this).size();
        action(Glyph.SAVE, "תמונות וסרטונים שמורים",
                ns == 0 ? "אפשר לצפות בהם גם בלי חיבור למחשב" : (ns == 1 ? "פריט אחד" : ns + " פריטים") + " · " + Fmt.size(Saved.totalSize(this)) + " · גם בלי חיבור",
                () -> {
                    startActivity(new Intent(this, SavedActivity.class));
                    overridePendingTransition(R.anim.in_left, R.anim.stay);
                });

        section("חיבור");
        LinearLayout link = Th.row(this);
        link.setPadding(Th.dp(this, 24), Th.dp(this, 12), Th.dp(this, 24), Th.dp(this, 12));
        linkDot = Th.dot(this, Th.AMBER, 10);
        link.addView(linkDot);
        LinearLayout lc = Th.col(this);
        lc.setPadding(Th.dp(this, 16), 0, Th.dp(this, 16), 0);
        linkTitle = Th.text(this, "", 16, Th.TEXT, false);
        linkSub = Th.text(this, "", 13.5f, Th.SUB, false);
        googleSub = Th.text(this, "", 13.5f, Th.SUB, false);
        lc.addView(linkTitle);
        lc.addView(linkSub);
        lc.addView(googleSub);
        link.addView(lc, Th.lp(0, -2, 1));
        body.addView(link);
        fixRow = action(Glyph.LINK, "", "", () -> ChatLink.fix(this));
        BridgeState bridge = ChatLink.bridge();
        if (bridge.code >= BridgeState.NO_COMPUTER)
            toggle("לקבל הודעות גם ברקע", "כל עוד הטלפון מחובר למחשב. כשזה כבוי, ההודעות מגיעות רק כשהאפליקציה פתוחה, והדפדפן במחשב נסגר בינתיים.",
                    bridge.background, ChatLink::setBackground);

        section("חשבונות");
        accounts();

        section("התראות");
        toggle("התראות על הודעות חדשות", null, "notify", Prefs.notify(this));
        toggle("צליל", null, "sound", Prefs.sound(this));
        toggle("רטט", null, "vibrate", Prefs.vibrate(this));
        toggle("להציג גם במחשב", "ליד השעון, ואפשר לענות משם. אם כל התראות הטלפון כבר מוצגות במחשב, ההתראה לא תופיע שם פעמיים.", "onPc", Prefs.onPc(this));
        toggle("תוכן ההודעה בהתראה", "כשכבוי, ההתראה מציגה רק \"הודעה חדשה\"", "preview", Prefs.preview(this));
        if (Build.VERSION.SDK_INT >= 24) toggle("תשובה מתוך ההתראה", null, "reply", Prefs.replyFromNotif(this));
        TextView hint = Th.text(this, "להשתקת צ'אט מסוים: לחיצה ארוכה עליו ברשימה, או בתפריט שבתוך הצ'אט.", 13, Th.SUB, false);
        hint.setPadding(Th.dp(this, 24), Th.dp(this, 4), Th.dp(this, 24), Th.dp(this, 8));
        body.addView(hint);

        section("גוגל צ'אט");
        toggle("סימון כנקרא כשפותחים צ'אט", "כשזה כבוי, מסמנים ביד: בלחיצה ארוכה על הצ'אט, או בתפריט שבתוכו", "autoRead", Prefs.autoRead(this));
        toggle("סימון כנקרא גם בגוגל צ'אט", "כשפותחים צ'אט כאן, הוא מסומן כנקרא בכל המכשירים", "syncRead", Prefs.syncRead(this));
        toggle("לשלוח לבד כשהמחשב מתחבר", "הודעה שנכתבה בלי חיבור. כשזה כבוי, היא מחכה בצ'אט עד שלוחצים עליה ובוחרים לשלוח", "autoSend", Prefs.autoSend(this));
        toggle("מקש Enter שולח הודעה", "במקום מעבר שורה", "enterSends", Prefs.enterSends(this));

        section("תצוגה");
        String[] modes = {"לפי המערכת", "בהיר", "כהה"};
        action(Glyph.MOON, "ערכת נושא", modes[Prefs.theme(this)], () -> {
            Sheet s = Sheet.create(this, "ערכת נושא");
            for (int i = 0; i < 3; i++) {
                final int m = i;
                s.item(-1, modes[i], Th.TEXT, Prefs.theme(this) == i, () -> { Prefs.setTheme(this, m); recreate(); });
            }
            s.show();
        });

        section("אחסון");
        action(Glyph.IMAGE, "ניקוי תמונות וסרטונים שנצפו", Fmt.size(Pics.cacheSize(this)) + " · ה\"שמורים\" לא נמחקים", () -> {
            Pics.clearImages(this);
            Toast.makeText(this, "המטמון נוקה", Toast.LENGTH_SHORT).show();
            build();
        });
        action(Glyph.CLOSE, "מחיקת כל ההודעות מהטלפון", "הן ייטענו שוב מהמחשב", () -> {
            Sheet s = Sheet.create(this, "למחוק את כל ההודעות מהטלפון?");
            int waiting = Store.get(this).waitingAll();
            s.text("ההודעות נשארות בגוגל צ'אט, ויחזרו לטלפון בחיבור הבא למחשב." + (waiting == 0 ? "" : waiting == 1 ? "\n\nהודעה אחת עוד מחכה לשליחה. היא תימחק ולא תישלח." : "\n\n" + waiting + " הודעות עוד מחכות לשליחה. הן יימחקו ולא יישלחו."));
            s.item(Glyph.CLOSE, "מחיקה", Th.RED, false, () -> {
                Store.get(this).clearAll();
                Pics.clearImages(this);
                Toast.makeText(this, "ההודעות נמחקו", Toast.LENGTH_SHORT).show();
            });
            s.item(-1, "ביטול", null);
            s.show();
        });

        TextView about = Th.center(Th.text(this, "גשר צ'אט " + version() + "\nגוגל צ'אט דרך המחשב, עם גשר בלוטוס\n\nמבוסס על ביטיצ'אט מאת DHOC979\ngithub.com/Xnet2/btchat", 12.5f, Th.HINT, false));
        about.setPadding(Th.dp(this, 24), Th.dp(this, 28), Th.dp(this, 24), 0);
        about.setLineSpacing(0, 1.2f);
        about.setOnClickListener(v -> ChatLink.browse(this, "https://github.com/Xnet2/btchat"));
        body.addView(about, Th.lp(-1, -2));
        onLinkChanged();
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    private static String accountsKey() { return ChatLink.connected() + "|" + ChatLink.pending + "|" + ChatLink.bridge().code + "|" + ChatLink.bridge().background; }

    /** החשבונות שבדפדפן הנפרד של המחשב: הוספה והסרה. */
    private void accounts() {
        built = accountsKey() + Store.accounts(this);
        JSONArray all = Store.accounts(this), wait = ChatLink.pending;
        java.util.Set<Integer> waiting = new java.util.HashSet<>();
        for (int i = 0; wait != null && i < wait.length(); i++) if (wait.optJSONObject(i) != null) waiting.add(wait.optJSONObject(i).optInt("i"));
        for (int i = 0; i < all.length(); i++) {
            JSONObject a = all.optJSONObject(i);
            if (a == null || waiting.contains(a.optInt("i", -1))) continue;
            String mail = a.optString("e");
            action(Glyph.PERSON, a.optString("n", mail), mail, () -> remove(a.optString("n", mail), a.optInt("i", -1)));
        }
        for (int i = 0; wait != null && i < wait.length(); i++) {
            JSONObject a = wait.optJSONObject(i);
            if (a == null) continue;
            int n = a.optInt("i");
            action(Glyph.PERSON, n == 0 ? "החשבון הראשון" : "חשבון נוסף", a.optString("st"), () -> {
                if (!a.optBoolean("login")) { if (n > 0) remove("החשבון הנוסף", n); return; }
                Sheet s = Sheet.create(this, n == 0 ? "החשבון הראשון" : "חשבון נוסף");
                String chat = "https://chat.google.com/" + (n > 0 ? "u/" + n + "/" : "");
                s.item(Glyph.LINK, "התחברות", () -> ChatLink.login(this, n == 0 ? chat : "https://accounts.google.com/AddSession?continue=" + android.net.Uri.encode(chat)));
                if (n > 0) s.item(Glyph.CLOSE, "הסרה מהרשימה", () -> ChatLink.removeAccount(n));
                s.show();
            });
        }
        if (ChatLink.connected()) action(Glyph.LINK, "הוספת חשבון", "מתחברים אליו פעם אחת בדפדפן הנפרד שבמחשב", () -> ChatLink.addAccount(this));
        else if (all.length() == 0) action(Glyph.PERSON, "עוד אין חשבון", "הוא יופיע כאן אחרי החיבור הראשון למחשב", () -> { });
    }

    private void remove(String name, int index) {
        if (index < 0 || !ChatLink.connected()) { Toast.makeText(this, "אין חיבור למחשב", Toast.LENGTH_SHORT).show(); return; }
        Sheet s = Sheet.create(this, name);
        s.text("ההסרה היא מהרשימה כאן בלבד. בדפדפן שבמחשב החשבון נשאר מחובר, ושום הודעה לא נמחקת בגוגל צ'אט.");
        s.item(Glyph.CLOSE, "הסרה מהרשימה", Th.RED, false, () -> ChatLink.removeAccount(index));
        s.item(-1, "ביטול", null);
        s.show();
    }

    private void section(String s) {
        TextView t = Th.text(this, s, 14, Th.PRIMARY, true);
        t.setPadding(Th.dp(this, 24), Th.dp(this, 20), Th.dp(this, 24), Th.dp(this, 6));
        body.addView(t);
    }

    private interface Set { void set(boolean on); }

    private void toggle(String title, String sub, String key, boolean value) {
        toggle(title, sub, value, on -> {
            Prefs.set(this, key, on);
            if (key.equals("sound") || key.equals("vibrate")) Notifier.channels(this);
        });
    }

    private void toggle(String title, String sub, boolean value, Set set) {
        LinearLayout row = Th.row(this);
        row.setPadding(Th.dp(this, 24), Th.dp(this, 12), Th.dp(this, 24), Th.dp(this, 12));
        row.setMinimumHeight(Th.dp(this, 56));
        LinearLayout c = Th.col(this);
        c.addView(Th.text(this, title, 16, Th.TEXT, false));
        if (sub != null) {
            TextView s = Th.text(this, sub, 13.5f, Th.SUB, false);
            s.setPadding(0, Th.dp(this, 2), 0, 0);
            c.addView(s);
        }
        row.addView(c, Th.lp(0, -2, 1));
        Toggle t = new Toggle(this, value);
        t.setListener(set::set);
        LinearLayout.LayoutParams tp = Th.lp(-2, -2);
        tp.setMargins(Th.dp(this, 16), 0, Th.dp(this, 16), 0);
        row.addView(t, tp);
        row.setOnClickListener(v -> t.setOn(!t.isOn(), true));
        row.setBackgroundDrawable(Th.ripple(0));
        body.addView(row);
    }

    private View action(int glyph, String title, String sub, Runnable r) {
        LinearLayout row = Th.row(this);
        row.setPadding(Th.dp(this, 24), Th.dp(this, 12), Th.dp(this, 24), Th.dp(this, 12));
        row.setMinimumHeight(Th.dp(this, 56));
        row.setBackgroundDrawable(Th.ripple(0));
        Glyph g = new Glyph(this, glyph, Th.SUB);
        row.addView(g, Th.lp(Th.dp(this, 24), Th.dp(this, 24)));
        LinearLayout c = Th.col(this);
        c.setPadding(Th.dp(this, 16), 0, Th.dp(this, 16), 0);
        c.addView(Th.text(this, title, 16, Th.TEXT, false));
        if (sub != null && sub.length() > 0) c.addView(Th.text(this, sub, 13.5f, Th.SUB, false));
        row.addView(c, Th.lp(0, -2, 1));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setOnClickListener(v -> r.run());
        body.addView(row);
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Th.load(this);
        if (Th.dark != createdDark) { recreate(); return; }
        ChatLink.listener = this;
        build();   // למשל מספר השמורים, אחרי חזרה מהמסך שלהם
    }

    @Override
    public void finish() {
        super.finish();
        // נסגר לאותו צד שממנו נפתח (כפתור התפריט בצד ימין)
        overridePendingTransition(R.anim.stay, R.anim.out_right);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ChatLink.listener == this) ChatLink.listener = null;
    }

    @Override
    public void onLinkChanged() {
        if (linkTitle == null) return;
        // חשבון התחבר, או שהמתג ברקע השתנה בגשר עצמו
        if (!built.equals(accountsKey() + Store.accounts(this))) { build(); return; }
        BridgeState s = ChatLink.bridge();
        boolean on = ChatLink.connected();
        linkTitle.setText(on ? "מחובר למחשב" + (s.computer.length() > 0 ? ": " + s.computer : "") : s.ready() ? "מתחבר למחשב…" : s.text());
        String pc = Prefs.pcName(this);
        linkSub.setText(on ? (s.wifi ? "בוויפי" : "בבלוטוס") : s.code == BridgeState.NO_COMPUTER && pc.length() > 0 ? "המחשב האחרון: " + pc : "דרך גשר בלוטוס");
        linkDot.setBackgroundDrawable(Th.round(on && Store.googleOk ? Th.GREEN : Th.AMBER, Th.dp(this, 5)));
        googleSub.setVisibility(on ? View.VISIBLE : View.GONE);
        googleSub.setText(Store.googleOk ? "גוגל צ'אט: מחובר" : "גוגל צ'אט: " + (Store.googleMsg.length() > 0 ? Store.googleMsg : "מתחבר…"));
        fixRow.setVisibility(ChatLink.canFix() ? View.VISIBLE : View.GONE);
        if (ChatLink.canFix()) {
            LinearLayout texts = (LinearLayout) ((LinearLayout) fixRow).getChildAt(1);
            ((TextView) texts.getChildAt(0)).setText(s.code == BridgeState.NOT_APPROVED ? "אישור בגשר בלוטוס" : "התחברות לחשבון גוגל");
        }
    }
}
