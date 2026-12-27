package com.btbridge.gemini;

import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** התשובות של ג'מיני כתובות ב-Markdown. כאן הן מתחלקות לחלקים, ובתוך כל חלק לעיצוב של המילים. */
final class Md {
    static final int TEXT = 0, HEADING = 1, ITEM = 2, CODE = 3, TABLE = 4, QUOTE = 5, LINE = 6, MATH = 7;

    static final class Block {
        final int kind;
        /** הטקסט; בקוד: הקוד עצמו. */
        String s = "";
        /** דרגת הכותרת, או כמה הפריט פנימי. */
        int level;
        /** הסימן של פריט ברשימה, או השפה של הקוד. */
        String mark = "";
        List<String[]> rows;

        Block(int kind) { this.kind = kind; }

        /** שני חלקים עם אותו מפתח נראים אותו דבר. */
        String key() {
            StringBuilder b = new StringBuilder().append(kind).append('/').append(level).append('/').append(mark).append('/').append(s);
            if (rows != null) for (String[] r : rows) { b.append('\n'); for (String c : r) b.append(c).append('\t'); }
            return b.toString();
        }
    }

    private static final Pattern FENCE = Pattern.compile("^\\s*(```+|~~~+)\\s*([^`]*)$"), HEAD = Pattern.compile("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$"),
            LIST = Pattern.compile("^(\\s*)([-*+•]|\\d{1,4}[.)])\\s+(.*)$"), RULE = Pattern.compile("^\\s*([-*_])(\\s*\\1){2,}\\s*$"),
            UNDER = Pattern.compile("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$");

    static List<Block> parse(String text) {
        List<Block> all = new ArrayList<>();
        String[] l = text.replace("\r", "").split("\n", -1);
        Block now = null;
        for (int i = 0; i < l.length; i++) {
            String s = l[i], t = s.trim();
            Matcher m;
            if ((m = FENCE.matcher(s)).matches()) {
                Block b = new Block(CODE);
                String end = m.group(1);
                b.mark = m.group(2).trim();
                int pad = s.indexOf(end);
                StringBuilder c = new StringBuilder();
                for (i++; i < l.length && !l[i].trim().startsWith(end); i++) c.append(c.length() == 0 ? "" : "\n").append(unpad(l[i], pad));
                b.s = c.toString();
                all.add(b);
                now = null;
            } else if (t.startsWith("$$") || t.startsWith("\\[")) {
                String end = t.startsWith("$$") ? "$$" : "\\]", in = t.substring(2);
                StringBuilder c = new StringBuilder();
                int e = in.indexOf(end);
                if (e >= 0) c.append(in, 0, e);
                else {
                    c.append(in);
                    for (i++; i < l.length; i++) {
                        e = l[i].indexOf(end);
                        if (e >= 0) { c.append(' ').append(l[i], 0, e); break; }
                        c.append(' ').append(l[i]);
                    }
                }
                Block b = new Block(MATH);
                b.s = Tex.plain(c.toString());
                if (!b.s.isEmpty()) all.add(b);
                now = null;
                // מה שכתוב אחרי הנוסחה באותה שורה
                String rest = i >= l.length || e < 0 ? "" : (c.length() == e && in.startsWith(c.toString()) ? in : l[i]).substring(e + 2).trim();
                if (rest.length() > 1) { now = new Block(TEXT); now.s = rest; all.add(now); }
            } else if (t.isEmpty()) {
                // שורה ריקה בתוך פריט: מה שמוזח אחריה עוד שייך לו
                if (now == null || now.kind != ITEM || i + 1 >= l.length || !l[i + 1].startsWith("  ") || LIST.matcher(l[i + 1]).matches() || FENCE.matcher(l[i + 1]).matches()) now = null;
                else now.s += "\n";
            } else if ((m = HEAD.matcher(s)).matches()) {
                Block b = new Block(HEADING);
                b.level = m.group(1).length();
                b.s = m.group(2);
                all.add(b);
                now = null;
            } else if (RULE.matcher(s).matches()) {
                all.add(new Block(LINE));
                now = null;
            } else if (t.contains("|") && i + 1 < l.length && l[i + 1].contains("|") && UNDER.matcher(l[i + 1]).matches()) {
                Block b = new Block(TABLE);
                b.rows = new ArrayList<>();
                b.rows.add(cells(t));
                for (i += 2; i < l.length && l[i].contains("|") && !l[i].trim().isEmpty(); i++) b.rows.add(cells(l[i].trim()));
                i--;
                all.add(b);
                now = null;
            } else if ((m = LIST.matcher(s)).matches()) {
                now = new Block(ITEM);
                now.level = Math.min(4, m.group(1).replace("\t", "    ").length() / 2);
                now.mark = Character.isDigit(m.group(2).charAt(0)) ? m.group(2) : "•";
                now.s = m.group(3);
                all.add(now);
            } else if (t.startsWith(">")) {
                String q = t.substring(1).trim();
                if (now == null || now.kind != QUOTE) { now = new Block(QUOTE); now.s = q; all.add(now); } else now.s += "\n" + q;
            } else if (now != null) now.s += "\n" + t;
            else { now = new Block(TEXT); now.s = t; all.add(now); }
        }
        return all;
    }

    private static String unpad(String s, int n) { int i = 0; while (i < n && i < s.length() && s.charAt(i) == ' ') i++; return s.substring(i); }

    private static String[] cells(String s) {
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.substring(0, s.length() - 1);
        String[] c = s.split("(?<!\\\\)\\|", -1);
        for (int i = 0; i < c.length; i++) c[i] = c[i].trim().replace("\\|", "|");
        return c;
    }

    // ---------------------------------------------------------------- המילים

    /** קישור. נפתח בדפדפן של הגשר: לטלפון אולי אין אינטרנט. */
    private static final class Url extends ClickableSpan {
        private final String url;
        Url(String url) { this.url = url; }
        @Override public void onClick(View v) { Link.browse(v.getContext(), url); }
        @Override public void updateDrawState(TextPaint p) { p.setColor(Ui.ACCENT); p.setUnderlineText(false); }
    }

    private static final Pattern WEB = Pattern.compile("https?://[^\\s<>\"'`|*\\])}]+");

    static SpannableStringBuilder words(String s) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        words(s, b, 0);
        return b;
    }

    private static void span(SpannableStringBuilder b, int from, Object... all) {
        if (b.length() > from) for (Object x : all) b.setSpan(x, from, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static void words(String s, SpannableStringBuilder b, int deep) {
        int n = s.length();
        for (int i = 0; i < n; ) {
            char c = s.charAt(i);
            int at = b.length(), e;
            if (c == '\\' && i + 1 < n) {
                if (s.charAt(i + 1) == '(' && (e = s.indexOf("\\)", i + 2)) > 0) { math(s.substring(i + 2, e), b); i = e + 2; continue; }
                if ("\\`*_{}[]()#+-.!|~$<>\"'".indexOf(s.charAt(i + 1)) >= 0) { b.append(s.charAt(i + 1)); i += 2; continue; }
            }
            if (c == '`') {
                int k = 1;
                while (i + k < n && s.charAt(i + k) == '`') k++;
                String mark = s.substring(i, i + k);
                if ((e = s.indexOf(mark, i + k)) > 0) {
                    b.append(s.substring(i + k, e).trim());
                    span(b, at, new TypefaceSpan("monospace"), new BackgroundColorSpan(Ui.FIELD));
                    i = e + k;
                    continue;
                }
            }
            if (deep < 6 && (c == '*' || c == '_' || c == '~')) {
                boolean two = i + 1 < n && s.charAt(i + 1) == c;
                String mark = two ? "" + c + c : "" + c;
                e = c == '~' && !two ? -1 : close(s, i, mark);
                if (e > 0) {
                    words(s.substring(i + mark.length(), e), b, deep + 1);
                    span(b, at, c == '~' ? new StrikethroughSpan() : new StyleSpan(two ? Typeface.BOLD : Typeface.ITALIC));
                    i = e + mark.length();
                    continue;
                }
                // סימן שעוד לא נסגר, כי התשובה עוד נכתבת או שהוא באמת כוכבית
                b.append(mark);
                i += mark.length();
                continue;
            }
            if (c == '[' || c == '!' && i + 1 < n && s.charAt(i + 1) == '[') {
                int from = c == '[' ? i + 1 : i + 2, mid = s.indexOf("](", from);
                e = mid < 0 ? -1 : s.indexOf(')', mid);
                if (e > 0 && s.indexOf('\n', from) < 0 | s.indexOf('\n', from) > e) {
                    String url = s.substring(mid + 2, e).trim().split("\\s")[0];
                    words(s.substring(from, mid), b, 6);
                    if (b.length() == at) b.append(url);
                    if (url.startsWith("http://") || url.startsWith("https://")) span(b, at, new Url(url));
                    i = e + 1;
                    continue;
                }
            }
            if (c == '$' && s.startsWith("$$", i) && (e = s.indexOf("$$", i + 2)) > i + 2) { math(s.substring(i + 2, e), b); i = e + 2; continue; }
            if (c == '$' && (e = s.indexOf('$', i + 1)) > i + 1 && s.charAt(i + 1) != ' ' && s.charAt(e - 1) != ' ' && !(e + 1 < n && Character.isDigit(s.charAt(e + 1))) && s.substring(i, e).indexOf('\n') < 0) {
                math(s.substring(i + 1, e), b);
                i = e + 1;
                continue;
            }
            if (c == 'h' && s.startsWith("http", i)) {
                Matcher m = WEB.matcher(s);
                if (m.find(i) && m.start() == i) {
                    String url = m.group().replaceAll("[.,;:!?]+$", "");
                    b.append(url);
                    span(b, at, new Url(url));
                    i += url.length();
                    continue;
                }
            }
            if (c == '<' && s.regionMatches(true, i, "<br", 0, 3) && (e = s.indexOf('>', i)) > 0 && e - i < 7) { b.append('\n'); i = e + 1; continue; }
            b.append(c);
            i++;
        }
    }

    /** איפה נסגר הסימן, או 1-. קו תחתון באמצע מילה הוא חלק ממנה. */
    private static int close(String s, int i, String mark) {
        int k = mark.length(), n = s.length();
        char c = mark.charAt(0);
        if (i + k >= n || Character.isWhitespace(s.charAt(i + k))) return -1;
        if (c == '_' && i > 0 && Character.isLetterOrDigit(s.charAt(i - 1))) return -1;
        for (int e = i + k + 1; (e = s.indexOf(mark, e)) > 0; e++) {
            if (Character.isWhitespace(s.charAt(e - 1)) || s.charAt(e - 1) == '\\') continue;
            boolean next = e + k < n && s.charAt(e + k) == c;
            // כוכבית אחת לא נסגרת בתוך שתיים
            if (k == 1 && next) { e++; continue; }
            if (c == '_' && e + k < n && Character.isLetterOrDigit(s.charAt(e + k))) continue;
            // שלוש ביחד: הפנימית נסגרת קודם
            return k == 2 && next ? e + 1 : e;
        }
        return -1;
    }

    /** תווים שאומרים "משמאל לימין" מסביב, כדי שנוסחה בתוך משפט בעברית לא תתהפך. */
    private static void math(String s, SpannableStringBuilder b) {
        int at = b.length();
        b.append('\u2066').append(Tex.plain(s).replace("\n", " ")).append('\u2069');
        b.setSpan(new TypefaceSpan("serif"), at, b.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // ---------------------------------------------------------------- בלי עיצוב

    /** להעתקה, לשיתוף ולהתראה. */
    static String plain(String text) {
        StringBuilder b = new StringBuilder();
        int was = -1;
        for (Block x : parse(text)) {
            if (was >= 0) b.append(x.kind == ITEM && was == ITEM ? "\n" : "\n\n");
            was = x.kind;
            switch (x.kind) {
                case ITEM: for (int i = 0; i < x.level; i++) b.append("  "); b.append(x.mark).append(' ').append(words(x.s)); break;
                case CODE: case MATH: b.append(x.s); break;
                case LINE: b.append("———"); break;
                case TABLE:
                    for (int r = 0; r < x.rows.size(); r++) {
                        if (r > 0) b.append('\n');
                        for (int c = 0; c < x.rows.get(r).length; c++) b.append(c > 0 ? " | " : "").append(words(x.rows.get(r)[c]));
                    }
                    break;
                default: b.append(words(x.s));
            }
        }
        // בלי סימני הכיוון של הנוסחאות
        return b.toString().replaceAll("[\u2066\u2069]", "");
    }
}
