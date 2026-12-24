package com.btbridge.chat;

import android.app.Activity;
import android.text.InputType;
import android.widget.EditText;

import org.json.JSONObject;

/** הסטטוס שלי, כמו בתפריט של גוגל צ'אט: אוטומטי, לא להפריע, לא פעיל, וסטטוס כתוב. */
final class MyStatus {
    private MyStatus() { }

    private static final String[] TIMES = {"חצי שעה", "שעה", "4 שעות", "יממה", "שבוע"};
    private static final int[] MINUTES = {30, 60, 240, 1440, 10080};

    static void open(Activity a, String acc) {
        String err = ChatLink.ask("me", acc + "|", o -> { if (!a.isFinishing()) show(a, acc, o); });
        if (err != null) ChatActions.toast(a, err);
    }

    private static void show(Activity a, String acc, JSONObject o) {
        if (o.optString("err").length() > 0) { ChatActions.toast(a, o.optString("err")); return; }
        boolean dnd = o.optInt("d") == 2, away = !dnd && !o.optBoolean("sh", true);
        String text = o.optString("st"), written = (o.optString("se") + " " + text).trim();
        Sheet s = Sheet.create(a, "הסטטוס שלי");
        s.item(Glyph.CHECK, "אוטומטי", Th.TEXT, !dnd && !away, () -> set(a, acc, "auto", 0, "", ""));
        s.item(Glyph.BELL_OFF, "לא להפריע", Th.TEXT, dnd, () -> times(a, "לא להפריע, למשך", m -> set(a, acc, "dnd", m, "", "")));
        s.item(Glyph.MOON, "להופיע כלא פעיל", Th.TEXT, away, () -> set(a, acc, "away", 0, "", ""));
        s.item(Glyph.EDIT, written.length() > 0 ? "סטטוס: " + written : "הוספת סטטוס", () -> write(a, acc, text));
        if (written.length() > 0) s.item(Glyph.CLOSE, "מחיקת הסטטוס", () -> set(a, acc, "text", 0, "", ""));
        s.show();
    }

    private interface Pick { void minutes(int m); }

    private static void times(Activity a, String title, Pick p) {
        Sheet s = Sheet.create(a, title);
        for (int i = 0; i < TIMES.length; i++) {
            final int m = MINUTES[i];
            s.item(Glyph.CLOCK, TIMES[i], () -> p.minutes(m));
        }
        s.show();
    }

    private static void write(Activity a, String acc, String now) {
        Sheet s = Sheet.create(a, "סטטוס");
        EditText t = s.input("למשל: בשיעור", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        t.setText(now);
        t.setSelection(t.length());
        s.item(Glyph.CHECK, "המשך", () -> {
            String text = t.getText().toString().trim();
            if (text.length() > 0) times(a, "להציג את הסטטוס למשך", m -> set(a, acc, "text", m, text, "💬"));
        });
        s.show();
    }

    private static void set(Activity a, String acc, String mode, int minutes, String text, String emoji) {
        String err = ChatLink.ask("me-set", acc + "|", o ->
                ChatActions.toast(a, o.optString("err").length() > 0 ? "הסטטוס לא השתנה: " + o.optString("err") : "הסטטוס עודכן"),
                "mode", mode, "min", minutes, "st", text, "se", emoji);
        if (err != null) ChatActions.toast(a, err);
    }
}
