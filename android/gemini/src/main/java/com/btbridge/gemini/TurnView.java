package com.btbridge.gemini;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** שאלה אחת והתשובה שלה: בועה של השאלה, ומתחתיה התשובה לרוחב המסך. */
@SuppressLint("ViewConstructor")
final class TurnView extends LinearLayout {
    interface Taps {
        /** שאלה שמחכה או שלא נשלחה: מה לעשות איתה. */
        void onPending(JSONObject x);
        void onNext(String question);
        void onShare(String text);
    }

    /** המזהה של השאלה, או המפתח שלה כל עוד היא בדרך. */
    final String id;
    private final Taps taps;
    private final LinearLayout top, bottom;
    private final TextView status;
    private final AnswerView answer;
    private String question = "", bottomKey = "";

    TurnView(Context c, String id, Taps taps) {
        super(c);
        this.id = id;
        this.taps = taps;
        setOrientation(VERTICAL);
        int side = Ui.dp(c, Ui.narrow(c) ? 12 : 18);
        setPaddingRelative(side, Ui.dp(c, 10), side, Ui.dp(c, 14));
        top = Ui.col(c);
        top.setGravity(Gravity.END);
        addView(top, Ui.lp(Ui.MATCH, Ui.WRAP));
        status = Ui.text(c, "", 14, Ui.SUB, false);
        status.setPaddingRelative(0, Ui.dp(c, 8), 0, Ui.dp(c, 8));
        status.setLineSpacing(0, 1.15f);
        addView(status, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 6), 0, 0));
        answer = new AnswerView(c);
        addView(answer, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 12), 0, 0));
        bottom = Ui.col(c);
        addView(bottom, Ui.lp(Ui.MATCH, Ui.WRAP));
    }

    /** תשובה שלמה. ההצעות להמשך מופיעות רק באחרונה. */
    void done(JSONObject t, boolean last) {
        ask(t.optString("q"), t.optJSONArray("f"));
        String a = t.optString("a");
        answer.set(a);
        answer.setVisibility(a.isEmpty() ? GONE : VISIBLE);
        status(a.isEmpty() ? "אין כאן תשובה בטקסט. אפשר לראות אותה בג'מיני במחשב" : "", false, null);
        String key = last + "/" + t.optString("m") + "/" + t.optJSONArray("next") + "/" + a.hashCode();
        if (key.equals(bottomKey)) return;
        bottomKey = key;
        bottom.removeAllViews();
        Context c = getContext();
        LinearLayout row = Ui.row(c);
        if (!a.isEmpty()) {
            row.addView(Ui.button(c, R.drawable.ic_copy, Ui.SUB, "העתקת התשובה", v -> AnswerView.copy(c, Md.plain(a))));
            row.addView(Ui.button(c, R.drawable.ic_share, Ui.SUB, "שיתוף התשובה", v -> taps.onShare(Md.plain(a))));
        }
        TextView m = Ui.line(Ui.text(c, t.optString("m"), 12, Ui.SUB, false));
        row.addView(m, Ui.margins(Ui.grow(), Ui.dp(c, 8), 0, 0, 0));
        // הסמל הראשון מיושר עם הטקסט, ולא עם השוליים של הכפתור
        bottom.addView(row, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), -Ui.dp(c, Ui.narrow(c) ? 8 : 12), Ui.dp(c, 2), 0, 0));
        JSONArray next = t.optJSONArray("next");
        for (int i = 0; last && next != null && i < next.length(); i++) {
            JSONArray n = next.optJSONArray(i);
            if (n == null || n.optString(1).isEmpty()) continue;
            TextView p = Ui.text(c, n.optString(0).isEmpty() ? n.optString(1) : n.optString(0), 14.5f, Ui.TEXT, false);
            p.setLineSpacing(0, 1.15f);
            p.setPaddingRelative(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10));
            p.setBackground(Ui.press(Ui.outline(0, Ui.dp(c, 18), Ui.CHIP, Ui.dp(c, 1)), Ui.dp(c, 18)));
            p.setOnClickListener(v -> taps.onNext(n.optString(1)));
            bottom.addView(p, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, Ui.dp(c, 8), 0, 0));
        }
    }

    /** שאלה שעוד בדרך, עם מה שכבר נכתב מהתשובה. */
    void pending(JSONObject x) {
        ask(x.optString("q"), x.optJSONArray("files"));
        String a = x.optString("a"), state = x.optString("state");
        answer.set(a);
        answer.setVisibility(a.isEmpty() ? GONE : VISIBLE);
        OnClickListener tap = v -> taps.onPending(x);
        switch (state) {
            case "sending": status(a.isEmpty() ? "חושב…" : "", false, null); break;
            case "held": status("לא נשלחה. הקש כדי לשלוח", false, tap); break;
            case "failed": status(x.optString("err") + "\nהקש לניסיון נוסף", true, tap); break;
            // התשובה נקטעה בניתוק: השאלה כבר נשלחה, והמחשב יביא את התשובה ולא ישאל שוב
            default: status(a.isEmpty() || Link.ready() ? Link.when() : "התשובה נקטעה. היא תושלם כשהמחשב יתחבר", false, tap);
        }
    }

    private void status(String s, boolean bad, OnClickListener tap) {
        status.setText(s);
        status.setTextColor(bad ? Ui.ERROR : Ui.SUB);
        status.setOnClickListener(tap);
        status.setClickable(tap != null);
        status.setVisibility(s.isEmpty() ? GONE : VISIBLE);
    }

    private void ask(String q, JSONArray files) {
        String key = q + "\n" + files;
        if (key.equals(question)) return;
        question = key;
        top.removeAllViews();
        Context c = getContext();
        for (int i = 0; files != null && i < files.length(); i++) {
            // בשאלה שנענתה: [שם, סוג]. בשאלה בדרך: {n, ty}
            JSONArray f = files.optJSONArray(i);
            JSONObject o = files.optJSONObject(i);
            String name = f != null ? f.optString(0) : o == null ? "" : o.optString("n"), type = f != null ? f.optString(1) : o == null ? "" : o.optString("ty");
            LinearLayout l = file(c, name, type);
            top.addView(l, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 40), 0, 0, Ui.dp(c, 6)));
        }
        TextView t = Ui.text(c, q, Ui.narrow(c) ? 15 : 16, Ui.TEXT, false);
        t.setLineSpacing(0, 1.2f);
        t.setTextIsSelectable(true);
        t.setPaddingRelative(Ui.dp(c, 16), Ui.dp(c, 11), Ui.dp(c, 16), Ui.dp(c, 11));
        t.setBackground(Ui.round(Ui.FIELD, Ui.dp(c, 22)));
        top.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, Ui.narrow(c) ? 24 : 48), 0, 0, 0));
    }

    /** קובץ מצורף: סמל ושם. */
    static LinearLayout file(Context c, String name, String type) {
        LinearLayout l = Ui.row(c);
        l.setBackground(Ui.outline(0, Ui.dp(c, 12), Ui.CHIP, Ui.dp(c, 1)));
        l.setPaddingRelative(Ui.dp(c, 10), Ui.dp(c, 7), Ui.dp(c, 12), Ui.dp(c, 7));
        l.addView(Ui.icon(c, type.startsWith("image/") ? R.drawable.ic_image : R.drawable.ic_insert_drive_file, Ui.ACCENT));
        TextView t = Ui.line(Ui.text(c, name, 13.5f, Ui.TEXT, false));
        t.setMaxWidth(Ui.dp(c, Ui.narrow(c) ? 110 : 180));
        l.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 6), 0, 0, 0));
        return l;
    }
}
