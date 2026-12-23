// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.URLSpan;
import android.view.MotionEvent;
import android.widget.TextView;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** קישורים בתוך הודעה: מסומנים בצבע קישור ובקו תחתון, ולחיצה עליהם נתפסת כאן (בלי לפתוח דפדפן לבד). */
final class Links {
    private Links() { }

    private static final Pattern URL = Pattern.compile("(?i)\\b((?:https?://|www\\.)[^\\s<>\"]+)");

    interface OnLink { void open(String url); }

    /** מוסיף סימון קישור לכל כתובת בטקסט (העיצוב הקיים נשמר). */
    static CharSequence apply(CharSequence text) {
        if (text == null || text.length() == 0) return text;
        Matcher m = URL.matcher(text);
        SpannableStringBuilder sb = null;
        while (m.find()) {
            int s = m.start(1), e = m.end(1);
            // סימני פיסוק בסוף משפט אינם חלק מהקישור
            while (e > s && ".,;:!?)]}'״׳‏‎".indexOf(text.charAt(e - 1)) >= 0) {
                if (text.charAt(e - 1) == ')' && text.subSequence(s, e).toString().indexOf('(') >= 0) break;
                e--;
            }
            if (e - s < 5) continue;
            String url = text.subSequence(s, e).toString();
            if (url.regionMatches(true, 0, "www.", 0, 4)) url = "http://" + url;
            if (sb == null) sb = new SpannableStringBuilder(text);
            sb.setSpan(new URLSpan(url), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb != null ? sb : text;
    }

    static boolean hasLink(CharSequence text) {
        return text != null && URL.matcher(text).find();
    }

    /** הקישור שבנקודה שנלחצה, או null. */
    static String at(TextView tv, MotionEvent ev) {
        CharSequence t = tv.getText();
        if (!(t instanceof Spanned)) return null;
        Layout layout = tv.getLayout();
        if (layout == null) return null;
        int x = (int) ev.getX() - tv.getTotalPaddingLeft() + tv.getScrollX();
        int y = (int) ev.getY() - tv.getTotalPaddingTop() + tv.getScrollY();
        int line = layout.getLineForVertical(y);
        if (x < layout.getLineLeft(line) - 8 || x > layout.getLineRight(line) + 8) return null;
        int off = layout.getOffsetForHorizontal(line, x);
        URLSpan[] spans = ((Spanned) t).getSpans(off, off, URLSpan.class);
        if (spans.length == 0 && off > 0) spans = ((Spanned) t).getSpans(off - 1, off - 1, URLSpan.class);
        return spans.length > 0 ? spans[0].getURL() : null;
    }

    /** לחיצה על קישור בטקסט → open. לחיצה במקום אחר עוברת הלאה (לבועה: תפריט, שליחה חוזרת וכו'). */
    static void clickable(TextView tv, OnLink open) {
        final String[] down = {null};
        tv.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = at(tv, ev);
                    return down[0] != null;
                case MotionEvent.ACTION_UP: {
                    String u = down[0];
                    down[0] = null;
                    if (u != null && u.equals(at(tv, ev))) open.open(u);
                    return u != null;
                }
                case MotionEvent.ACTION_CANCEL:
                    down[0] = null;
                    return false;
                default:
                    return down[0] != null;
            }
        });
    }
}
