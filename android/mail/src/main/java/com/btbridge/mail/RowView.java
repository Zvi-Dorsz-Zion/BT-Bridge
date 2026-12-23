package com.btbridge.mail;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** שורה אחת ברשימה: עיגול, שולח, שעה, נושא, תחילת ההודעה, כוכב וקבצים. */
@SuppressLint("ViewConstructor")
final class RowView extends FrameLayout {
    interface Taps { void open(JSONObject row); void pick(JSONObject row); void star(JSONObject row, boolean on); }

    final LinearLayout front;
    private final FrameLayout back;
    private final ImageView backIcon;
    private final AvatarView avatar;
    private final TextView who, when, subject, snippet;
    private final ImageView star;
    private final LinearLayout files, chips;
    private final int gap;
    JSONObject row;
    private boolean deletes;

    RowView(Context c, Taps taps) {
        super(c);
        boolean small = Ui.narrow(c);
        gap = Ui.dp(c, small ? 10 : 16);
        back = new FrameLayout(c);
        backIcon = Ui.icon(c, R.drawable.ic_archive, 0xFFFFFFFF);
        int bi = Ui.dp(c, 56);
        back.addView(backIcon, new LayoutParams(bi, bi, Gravity.CENTER_VERTICAL));
        back.setVisibility(GONE);
        addView(back, new LayoutParams(Ui.MATCH, Ui.MATCH));

        front = new LinearLayout(c);
        front.setPaddingRelative(gap, Ui.dp(c, small ? 9 : 12), gap - Ui.dp(c, 6), Ui.dp(c, small ? 9 : 12));
        avatar = new AvatarView(c);
        int a = Ui.dp(c, small ? 32 : 40);
        front.addView(avatar, Ui.margins(Ui.lp(a, a), 0, Ui.dp(c, 2), gap, 0));

        LinearLayout text = Ui.col(c), top = Ui.row(c), low = new LinearLayout(c), words = Ui.col(c);
        who = Ui.line(Ui.text(c, "", small ? 15 : 16, Ui.TEXT, false));
        when = Ui.line(Ui.text(c, "", 12, Ui.SUB, false));
        top.addView(who, Ui.grow());
        top.addView(when, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 8), 0, Ui.dp(c, 6), 0));
        subject = Ui.line(Ui.text(c, "", 14, Ui.TEXT, false));
        snippet = Ui.line(Ui.text(c, "", 14, Ui.SUB, false));
        chips = Ui.row(c);
        LinearLayout second = Ui.row(c);
        second.addView(snippet, Ui.grow());
        second.addView(chips, Ui.lp(Ui.WRAP, Ui.WRAP));
        words.addView(subject, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 3), 0, 0));
        words.addView(second, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 3), 0, 0));
        low.addView(words, Ui.grow());
        star = Ui.icon(c, R.drawable.ic_star_border, Ui.SUB);
        int s = Ui.dp(c, 36);
        star.setBackground(Ui.press(null, s / 2f));
        low.setGravity(Gravity.BOTTOM);
        low.addView(star, Ui.lp(s, s));
        files = Ui.row(c);
        text.addView(top, Ui.lp(Ui.MATCH, Ui.WRAP));
        text.addView(low, Ui.lp(Ui.MATCH, Ui.WRAP));
        text.addView(files, Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 6), Ui.dp(c, 6), 0));
        front.addView(text, Ui.grow());
        addView(front, new LayoutParams(Ui.MATCH, Ui.WRAP));

        front.setOnClickListener(v -> taps.open(row));
        front.setOnLongClickListener(v -> { taps.pick(row); return true; });
        avatar.setOnClickListener(v -> taps.pick(row));
        star.setOnClickListener(v -> taps.star(row, !Store.has(row, "^t")));
    }

    /** ההחלקה לצד. 0 = במקום. */
    void slide(float dx) {
        front.setTranslationX(dx);
        back.setVisibility(dx == 0 ? GONE : VISIBLE);
        if (dx == 0) return;
        backIcon.setImageResource(deletes ? R.drawable.ic_delete : R.drawable.ic_archive);
        back.setBackgroundColor(deletes ? Ui.DELETE : Ui.ARCHIVE);
        ((LayoutParams) backIcon.getLayoutParams()).gravity = Gravity.CENTER_VERTICAL | (dx > 0 ? Gravity.LEFT : Gravity.RIGHT);
        backIcon.requestLayout();
    }

    /** מי בשיחה: "דני, אני (3)". בתיבות של דואר שנשלח: למי, אם ידוע. */
    static CharSequence names(JSONObject row, String me, Store st) {
        Map<String, Boolean> all = new LinkedHashMap<>();
        JSONArray m = row.optJSONArray("m");
        int n = m == null ? 0 : m.length();
        boolean draft = false;
        for (int i = 0; i < n; i++) {
            JSONObject x = m.optJSONObject(i);
            if (Store.hasLabel(x, "^r")) { draft = true; continue; }
            String mail = x.optString("f"), name = mail.equalsIgnoreCase(me) ? "אני" : x.optString("n").isEmpty() ? mail.replaceAll("@.*", "") : x.optString("n");
            all.put(name, st.unreadMsg(x) || Boolean.TRUE.equals(all.get(name)));
        }
        SpannableStringBuilder b = new SpannableStringBuilder();
        for (String k : all.keySet()) {
            if (b.length() > 0) b.append(", ");
            // כשיש כמה אנשים: רק השם הפרטי, כמו בג'ימייל
            b.append(all.size() > 1 ? k.trim().split("\\s+")[0] : k);
        }
        if (draft) {
            if (b.length() > 0) b.append(", ");
            int at = b.length();
            b.append("טיוטה");
            b.setSpan(new ForegroundColorSpan(Ui.ERROR), at, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (n > 1) {
            int at = b.length();
            b.append("  ").append(String.valueOf(n));
            b.setSpan(new ForegroundColorSpan(Ui.SUB), at, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return b;
    }

    void show(JSONObject r, Store.Account a, Store st, Folder f, boolean picked, boolean swipeDeletes) {
        Context c = getContext();
        row = r;
        deletes = swipeDeletes;
        slide(0);
        boolean unread = st.unread(r);
        who.setText(names(r, a.key, st));
        Ui.bold(who, unread);
        who.setTextColor(Ui.TEXT);
        when.setText(Ui.when(r.optLong("t")));
        Ui.bold(when, unread);
        when.setTextColor(unread ? Ui.TEXT : Ui.SUB);
        subject.setText(r.optString("s").isEmpty() ? "(ללא נושא)" : r.optString("s"));
        Ui.bold(subject, unread);
        subject.setTextColor(unread ? Ui.TEXT : Ui.SUB);
        snippet.setText(r.optString("sn"));
        boolean on = Store.has(r, "^t");
        star.setImageResource(on ? R.drawable.ic_star : R.drawable.ic_star_border);
        star.setColorFilter(on ? Ui.STAR : Ui.SUB);
        star.setContentDescription(on ? "הסרת הכוכב" : "סימון בכוכב");
        // העיגול של מי שכתב אחרון, ולא אני
        JSONArray m = r.optJSONArray("m");
        JSONObject from = m.optJSONObject(m.length() - 1);
        for (int i = m.length() - 1; i >= 0; i--) if (!m.optJSONObject(i).optString("f").equalsIgnoreCase(a.key)) { from = m.optJSONObject(i); break; }
        avatar.set(from.optString("n"), from.optString("f"), picked);
        front.setBackground(Ui.press(new android.graphics.drawable.ColorDrawable(picked ? Ui.SELECTED : Ui.BG), 0));

        chips.removeAllViews();
        for (String[] l : a.labels)
            if (chips.getChildCount() < (Ui.narrow(c) ? 1 : 2) && !l[0].equals(f.label) && Store.has(r, l[0])) {
                TextView t = Ui.chip(c, l[1]);
                t.setMaxWidth(Ui.dp(c, 80));
                chips.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 4), 0, 0, 0));
            }
        files.removeAllViews();
        JSONArray at = r.optJSONArray("at");
        int n = at == null ? 0 : at.length(), most = Ui.narrow(c) ? 1 : 2;
        files.setVisibility(n == 0 ? GONE : VISIBLE);
        for (int i = 0; i < Math.min(n, most); i++) files.addView(file(c, at.optJSONArray(i).optString(0), at.optJSONArray(i).optString(1)));
        if (n > most) files.addView(Ui.text(c, "+" + (n - most), 13, Ui.SUB, false));
    }

    private static View file(Context c, String name, String type) {
        LinearLayout l = Ui.row(c);
        l.setBackground(Ui.outline(Color.TRANSPARENT, Ui.dp(c, 16), Ui.LINE, Ui.dp(c, 1)));
        l.setPaddingRelative(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6));
        ImageView i = Ui.icon(c, icon(name, type), tint(name, type));
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        l.addView(i, Ui.lp(Ui.dp(c, 18), Ui.dp(c, 18)));
        TextView t = Ui.line(Ui.text(c, name, 13, Ui.TEXT, false));
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setMaxWidth(Ui.dp(c, 96));
        l.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 6), 0, 0, 0));
        l.setLayoutParams(Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), 0, 0, Ui.dp(c, 6), 0));
        return l;
    }

    static int icon(String name, String type) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (type.startsWith("image/")) return R.drawable.ic_image;
        if (type.startsWith("video/")) return R.drawable.ic_movie;
        if (type.startsWith("audio/")) return R.drawable.ic_audiotrack;
        if (n.endsWith(".pdf") || type.equals("application/pdf")) return R.drawable.ic_picture_as_pdf;
        if (n.matches(".*\\.(zip|rar|7z|gz|tar)")) return R.drawable.ic_folder_zip;
        if (n.matches(".*\\.(xlsx?|csv|ods)")) return R.drawable.ic_table_chart;
        if (n.matches(".*\\.(docx?|rtf|odt|txt)") || type.startsWith("text/")) return R.drawable.ic_description;
        return R.drawable.ic_insert_drive_file;
    }

    static int tint(String name, String type) {
        int i = icon(name, type);
        if (i == R.drawable.ic_picture_as_pdf || i == R.drawable.ic_image || i == R.drawable.ic_movie) return 0xFFEA4335;
        if (i == R.drawable.ic_table_chart) return 0xFF34A853;
        return i == R.drawable.ic_description ? 0xFF4285F4 : Ui.SUB;
    }
}
