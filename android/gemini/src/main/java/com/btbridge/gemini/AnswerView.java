package com.btbridge.gemini;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** תשובה אחת, מעוצבת. כשנוסף לה טקסט, רק החלקים שהשתנו נבנים שוב. */
@SuppressLint("ViewConstructor")
final class AnswerView extends LinearLayout {
    private final List<String> keys = new ArrayList<>();
    private String shown = "";

    AnswerView(Context c) {
        super(c);
        setOrientation(VERTICAL);
    }

    void set(String md) {
        if (md.equals(shown)) return;
        shown = md;
        List<Md.Block> all = Md.parse(md);
        int same = 0;
        while (same < all.size() && same < keys.size() && all.get(same).key().equals(keys.get(same))) same++;
        // מאחורה, כי כל מחיקה מזיזה את מה שאחריה
        for (int i = keys.size() - 1; i >= same; i--) { removeViewAt(i); keys.remove(i); }
        for (int i = same; i < all.size(); i++) {
            Md.Block b = all.get(i);
            Md.Block was = i == 0 ? null : all.get(i - 1);
            int top = was == null ? 0 : b.kind == Md.ITEM && was.kind == Md.ITEM ? 7 : b.kind == Md.HEADING ? 20 : 12;
            addView(view(b), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(getContext(), top), 0, 0));
            keys.add(b.key());
        }
    }

    private float size() { return Ui.narrow(getContext()) ? 15 : 16; }

    static TextView words(Context c, String s, float sp, boolean bold) {
        TextView t = Ui.text(c, "", sp, Ui.TEXT, bold);
        SpannableStringBuilder b = Md.words(s);
        t.setText(b);
        t.setLineSpacing(0, 1.25f);
        t.setTextIsSelectable(true);
        // בלי זה ההקשה על קישור בתוך טקסט שאפשר לסמן לא פותחת אותו
        if (b.getSpans(0, b.length(), ClickableSpan.class).length > 0) t.setMovementMethod(LinkMovementMethod.getInstance());
        return t;
    }

    private View view(Md.Block b) {
        Context c = getContext();
        switch (b.kind) {
            case Md.HEADING: return words(c, b.s, size() + (b.level <= 1 ? 6 : b.level == 2 ? 4 : b.level == 3 ? 2 : 0), true);
            case Md.ITEM: {
                LinearLayout l = new LinearLayout(c);
                TextView m = Ui.text(c, b.mark, size(), Ui.TEXT, false);
                m.setLineSpacing(0, 1.25f);
                m.setMinWidth(Ui.dp(c, 20));
                l.setPaddingRelative(Ui.dp(c, 4 + b.level * (Ui.narrow(c) ? 10 : 18)), 0, 0, 0);
                l.addView(m, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(c, 4), 0));
                l.addView(words(c, b.s, size(), false), Ui.grow());
                return l;
            }
            case Md.QUOTE: {
                LinearLayout l = new LinearLayout(c);
                View line = new View(c);
                line.setBackground(Ui.round(Ui.CHIP, Ui.dp(c, 2)));
                l.addView(line, Ui.margins(Ui.lp(Ui.dp(c, 4), Ui.MATCH), 0, 0, Ui.dp(c, 12), 0));
                TextView t = words(c, b.s, size(), false);
                t.setTextColor(Ui.SUB);
                l.addView(t, Ui.grow());
                return l;
            }
            case Md.LINE: {
                // עטוף, כי הגובה של הקו נקבע במידות של עצמו
                LinearLayout l = Ui.col(c);
                l.addView(Ui.line(c));
                return l;
            }
            case Md.MATH: {
                TextView t = Ui.text(c, b.s, size() + 2, Ui.TEXT, false);
                t.setTypeface(Typeface.SERIF);
                t.setTextDirection(TEXT_DIRECTION_LTR);
                t.setTextAlignment(TEXT_ALIGNMENT_CENTER);
                t.setTextIsSelectable(true);
                return wide(t, false, true);
            }
            case Md.CODE: return code(b);
            case Md.TABLE: return table(b);
            default: return words(c, b.s, size(), false);
        }
    }

    /** מה שרחב מהמסך נגלל לצדדים בתוך עצמו. */
    private HorizontalScrollView wide(View v, boolean rtl, boolean center) {
        HorizontalScrollView s = new HorizontalScrollView(getContext());
        s.setLayoutDirection(rtl ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        s.setHorizontalScrollBarEnabled(false);
        s.setFillViewport(center);
        s.addView(v);
        // הסימון מתחיל מימין, גם באנדרואיד שמתחיל כל גלילה משמאל
        if (rtl) s.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View x, int a, int b, int c, int d, int e, int f, int g, int h) {
                s.removeOnLayoutChangeListener(this);
                s.post(() -> s.scrollTo(Math.max(0, v.getWidth() - s.getWidth()), 0));
            }
        });
        return s;
    }

    private View code(Md.Block b) {
        Context c = getContext();
        int side = Ui.dp(c, 14);
        LinearLayout l = Ui.col(c), head = Ui.row(c);
        l.setBackground(Ui.round(Ui.PANEL, Ui.dp(c, 12)));
        head.addView(Ui.line(Ui.text(c, b.mark.isEmpty() ? "קוד" : b.mark, 12.5f, Ui.SUB, false)), Ui.margins(Ui.grow(), side, 0, 0, 0));
        head.addView(Ui.button(c, R.drawable.ic_copy, Ui.SUB, "העתקת הקוד", v -> copy(c, b.s)));
        l.addView(head, Ui.lp(Ui.MATCH, Ui.dp(c, 42)));
        TextView t = Ui.text(c, b.s, 13.5f, Ui.TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextDirection(TEXT_DIRECTION_LTR);
        t.setGravity(Gravity.LEFT);
        t.setTextAlignment(TEXT_ALIGNMENT_GRAVITY);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(side, 0, side, side);
        t.setTextIsSelectable(true);
        l.addView(wide(t, false, false), Ui.lp(Ui.MATCH, Ui.WRAP));
        return l;
    }

    private View table(Md.Block b) {
        Context c = getContext();
        boolean rtl = false;
        int cols = 0;
        for (String[] r : b.rows) { cols = Math.max(cols, r.length); for (String s : r) rtl |= s.matches("(?s).*[א-ת].*"); }
        TableLayout t = new TableLayout(c);
        t.setLayoutDirection(rtl ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        t.setBackground(Ui.outline(0, Ui.dp(c, 12), Ui.LINE, Math.max(1, Ui.dp(c, 1))));
        int side = Ui.dp(c, Ui.narrow(c) ? 8 : 12), most = Ui.dp(c, Ui.narrow(c) ? 130 : 220);
        for (int r = 0; r < b.rows.size(); r++) {
            if (r > 0) t.addView(Ui.line(c));
            TableRow row = new TableRow(c);
            for (int i = 0; i < cols; i++) {
                TextView x = words(c, i < b.rows.get(r).length ? b.rows.get(r)[i] : "", 14.5f, r == 0);
                x.setMaxWidth(most);
                x.setPadding(side, Ui.dp(c, 9), side, Ui.dp(c, 9));
                row.addView(x);
            }
            t.addView(row);
        }
        return wide(t, rtl, false);
    }

    static void copy(Context c, String s) {
        ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(null, s));
        // מאנדרואיד 13 המערכת אומרת את זה בעצמה
        if (android.os.Build.VERSION.SDK_INT < 33) Link.toast(c, "הועתק");
    }
}
