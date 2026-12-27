package com.btbridge.gemini;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.Locale;

/** הצבעים (כמו בג'ימייל, בהיר וכהה), וכלי עזר לבניית המסכים בקוד. */
final class Ui {
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    static boolean dark;
    /** רקע; סרגל החיפוש; תפריט הצד; שורה נבחרת; טקסט; טקסט משני; קווים. */
    static int BG, FIELD, PANEL, SELECTED, TEXT, SUB, LINE;
    /** הדגשה; רקע של כפתור כתיבה והפריט הנבחר, והטקסט עליו. */
    static int ACCENT, ON_ACCENT, FAB, ON_FAB, PICK, ON_PICK;
    static int STAR, ERROR, SNACK, ON_SNACK, CHIP, ARCHIVE, DELETE;

    static void load(Context c) {
        int mode = Prefs.theme(c);
        boolean night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        dark = mode == 2 || mode == 0 && night;
        if (!dark) {
            BG = 0xFFFFFFFF; FIELD = 0xFFE9EEF6; PANEL = 0xFFF0F4F9; SELECTED = 0xFFC2E7FF; TEXT = 0xFF1F1F1F; SUB = 0xFF5F6368; LINE = 0xFFE1E3E1;
            ACCENT = 0xFF0B57D0; ON_ACCENT = 0xFFFFFFFF; FAB = 0xFFC2E7FF; ON_FAB = 0xFF001D35; PICK = 0xFFD3E3FD; ON_PICK = 0xFF041E49;
            STAR = 0xFFF4B400; ERROR = 0xFFB3261E; SNACK = 0xFF303030; ON_SNACK = 0xFFA8C7FA; CHIP = 0xFFE3E3E3; ARCHIVE = 0xFF188038; DELETE = 0xFFC5221F;
        } else {
            BG = 0xFF131314; FIELD = 0xFF282A2C; PANEL = 0xFF1E1F20; SELECTED = 0xFF004A77; TEXT = 0xFFE3E3E3; SUB = 0xFFA6A9AC; LINE = 0xFF333537;
            ACCENT = 0xFFA8C7FA; ON_ACCENT = 0xFF062E6F; FAB = 0xFF004A77; ON_FAB = 0xFFC2E7FF; PICK = 0xFF004A77; ON_PICK = 0xFFC2E7FF;
            STAR = 0xFFFDD663; ERROR = 0xFFF2B8B5; SNACK = 0xFFE3E3E3; ON_SNACK = 0xFF0B57D0; CHIP = 0xFF444746; ARCHIVE = 0xFF188038; DELETE = 0xFFC5221F;
        }
    }

    static int dp(Context c, float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics())); }

    /** מסך צר, כמו של טלפון קטן מאוד (240). */
    static boolean narrow(Context c) { return c.getResources().getConfiguration().screenWidthDp < 300; }

    // ---------------------------------------------------------------- חלון

    @SuppressWarnings("deprecation")
    static void window(Activity a, int color) {
        Window w = a.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(BG));
        w.getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        if (Build.VERSION.SDK_INT < 21) return;
        // בלי סמלים כהים בסרגל המצב (עד אנדרואיד 5) רקע בהיר מסתיר אותם
        w.setStatusBarColor(Build.VERSION.SDK_INT >= 23 || dark ? color : 0xFF757575);
        w.setNavigationBarColor(Build.VERSION.SDK_INT >= 27 || dark ? color : 0xFF000000);
        int f = 0;
        if (!dark && Build.VERSION.SDK_INT >= 23) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!dark && Build.VERSION.SDK_INT >= 27) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        w.getDecorView().setSystemUiVisibility(f);
    }

    /** מאנדרואיד 15 התוכן מצויר גם מתחת לסרגלי המערכת, ולכן מרחיקים אותו מהם. */
    static void insets(View root) {
        if (Build.VERSION.SDK_INT < 30) return;
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets b = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    // ---------------------------------------------------------------- רקעים

    static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    static GradientDrawable outline(int color, float radius, int line, int width) {
        GradientDrawable d = round(color, radius);
        d.setStroke(width, line);
        return d;
    }

    /** רקע עם תגובה ללחיצה. */
    static Drawable press(Drawable normal, float radius) {
        int on = dark ? 0x33FFFFFF : 0x1F000000;
        if (Build.VERSION.SDK_INT >= 21) return new RippleDrawable(ColorStateList.valueOf(on), normal, round(0xFFFFFFFF, radius));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(on, radius));
        s.addState(new int[]{}, normal == null ? new ColorDrawable(0) : normal);
        return s;
    }

    // ---------------------------------------------------------------- רכיבים

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        bold(t, bold);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        t.setTextDirection(View.TEXT_DIRECTION_ANY_RTL);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView line(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static void bold(TextView t, boolean on) {
        t.setTypeface(Typeface.create("sans-serif", on ? Typeface.BOLD : Typeface.NORMAL));
    }

    static ImageView icon(Context c, int res, int color) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        v.setScaleType(ImageView.ScaleType.CENTER);
        return v;
    }

    /** סמל שמצביע לכיוון: בעברית הוא הפוך. */
    static ImageView flip(ImageView v) { v.setScaleX(-1); return v; }

    static ImageView button(Context c, int res, int color, String what, View.OnClickListener click) {
        ImageView v = icon(c, res, color);
        int s = dp(c, narrow(c) ? 40 : 48);
        v.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        v.setBackground(press(null, s / 2f));
        v.setContentDescription(what);
        v.setOnClickListener(click);
        return v;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    static LinearLayout.LayoutParams grow() { return new LinearLayout.LayoutParams(0, WRAP, 1); }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int start, int top, int end, int bottom) {
        p.setMarginStart(start);
        p.setMarginEnd(end);
        p.topMargin = top;
        p.bottomMargin = bottom;
        return p;
    }

    static View line(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(lp(MATCH, Math.max(1, dp(c, 0.75f))));
        return v;
    }

    /** כפתור מעוגל עם סמל וטקסט, כמו "השב". */
    static LinearLayout pill(Context c, int res, boolean flip, String text, View.OnClickListener click) {
        LinearLayout l = row(c);
        l.setGravity(Gravity.CENTER);
        int h = dp(c, 40);
        l.setBackground(press(outline(0, h / 2f, dark ? 0xFF8E918F : 0xFF747775, dp(c, 1)), h / 2f));
        boolean small = narrow(c);
        l.setPaddingRelative(dp(c, small ? 6 : 14), 0, dp(c, small ? 6 : 14), 0);
        ImageView i = icon(c, res, SUB);
        if (flip) flip(i);
        if (!small) l.addView(i, lp(dp(c, 20), dp(c, 20)));
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        TextView t = line(text(c, text, small ? 12.5f : 14, TEXT, false));
        l.addView(t, margins(lp(WRAP, WRAP), small ? 0 : dp(c, 8), 0, 0, 0));
        l.setOnClickListener(click);
        l.setMinimumHeight(h);
        return l;
    }

    static TextView chip(Context c, String s) {
        TextView t = line(text(c, s, 11.5f, TEXT, false));
        t.setBackground(round(CHIP, dp(c, 4)));
        t.setPaddingRelative(dp(c, 6), dp(c, 3), dp(c, 6), dp(c, 3));
        return t;
    }

    // ---------------------------------------------------------------- טקסטים

    private static final String[] MONTHS = {"ינו׳", "פבר׳", "מרץ", "אפר׳", "מאי", "יוני", "יולי", "אוג׳", "ספט׳", "אוק׳", "נוב׳", "דצמ׳"};

    /** כמו ברשימה של ג'ימייל: היום שעה, השנה יום וחודש, ולפני כן תאריך מלא. */
    static String when(long t) {
        Calendar a = Calendar.getInstance(), n = Calendar.getInstance();
        a.setTimeInMillis(t);
        if (a.get(Calendar.YEAR) != n.get(Calendar.YEAR))
            return String.format(Locale.US, "%d.%d.%02d", a.get(Calendar.DAY_OF_MONTH), a.get(Calendar.MONTH) + 1, a.get(Calendar.YEAR) % 100);
        if (a.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR)) return clock(a);
        return a.get(Calendar.DAY_OF_MONTH) + " ב" + MONTHS[a.get(Calendar.MONTH)];
    }

    private static String clock(Calendar a) { return String.format(Locale.US, "%d:%02d", a.get(Calendar.HOUR_OF_DAY), a.get(Calendar.MINUTE)); }

    static String whenFull(long t) {
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(t);
        return a.get(Calendar.DAY_OF_MONTH) + " ב" + MONTHS[a.get(Calendar.MONTH)] + " " + a.get(Calendar.YEAR) + ", " + clock(a);
    }

    static String size(long n) {
        if (n < 1024 * 1024) return Math.max(1, n / 1024) + " ק״ב";
        return String.format(Locale.US, "%.1f", n / 1048576.0) + " מ״ב";
    }

    static String html(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }
}
