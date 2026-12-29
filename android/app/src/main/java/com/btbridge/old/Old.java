package com.btbridge.old;

import android.content.Context;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextPaint;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.EdgeEffect;
import androidx.core.view.SoftwareKeyboardControllerCompat;
import java.util.Locale;

/** What Compose calls and Android 4.4 doesn't have (android/oldcalls). From Android 5.0 on: the same call, and nothing else. */
@SuppressWarnings("deprecation")
public final class Old {
    private static final boolean NEW = Build.VERSION.SDK_INT >= 21;
    private static final int ALL = 31; // Canvas.ALL_SAVE_FLAG

    public static void setElevation(View v, float e) { if (NEW) v.setElevation(e); }
    public static float getElevation(View v) { return NEW ? v.getElevation() : 0; }
    public static void setClipToOutline(View v, boolean c) { if (NEW) v.setClipToOutline(c); else if (c) CLIPS.put(v, true); else CLIPS.remove(v); }
    public static boolean getClipToOutline(View v) { return NEW ? v.getClipToOutline() : CLIPS.containsKey(v); }
    /** Android 4.4 only (empty above it): the layers that want to be clipped by their shape. */
    private static final java.util.WeakHashMap<View, Boolean> CLIPS = new java.util.WeakHashMap<>();
    /** Compose keeps the place of an outline that didn't change but takes the size of the layer for it. It shows only where it clips by itself, so 4.4 counts again every time. */
    public static boolean sameOutline(Object a, Object b) { return NEW && (a == null ? b == null : a.equals(b)); }
    /** Whether a layer needs no path to clip by. A layer of 4.4 that wants to be clipped does what Compose does without hardware drawing. */
    public static boolean clipsByItself(Canvas c, View layer) { return NEW ? c.isHardwareAccelerated() : !CLIPS.containsKey(layer); }
    /** 4.4 draws letters by a hidden method that the wrapper of Compose doesn't pass on, so there it draws on the canvas itself. */
    public static void draw(android.text.Layout l, Canvas wrapper, Canvas real) { l.draw(NEW ? wrapper : real); }
    /** Until 4.4 such a path isn't shown with hardware drawing unless one more operation is in it (the documentation of getSegment). */
    public static boolean getSegment(PathMeasure m, float from, float to, Path p, boolean move) {
        boolean r = m.getSegment(from, to, p, move); if (!NEW) p.rLineTo(0, 0); return r; }
    /** A menu as high as the screen starts at the top of the window, which in 4.4 is under the phone's status bar. */
    public static void movePopup(WindowManager w, View popup, ViewGroup.LayoutParams at) {
        if (!NEW && at instanceof WindowManager.LayoutParams) {
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) at;
            Rect seen = new Rect();
            popup.getWindowVisibleDisplayFrame(seen);
            if (p.y >= 0 && p.y < seen.top) p.y = seen.top;
        }
        w.updateViewLayout(popup, at);
    }
    /** The library opens the phone's keyboard only from 5.0 on. In 4.4 this does the same thing that it does there. */
    public static void showKeyboard(SoftwareKeyboardControllerCompat keyboard, View in) {
        if (NEW) { keyboard.show(); return; }
        View v = in;
        if (v.onCheckIsTextEditor()) v.requestFocus(); else v = v.getRootView().findFocus();
        if (v == null) v = in.getRootView().findViewById(android.R.id.content);
        if (v == null || !v.hasWindowFocus()) return;
        final View at = v;
        at.post(new Runnable() { @Override public void run() { keyboard(at).showSoftInput(at, 0); } });
    }
    public static void hideKeyboard(SoftwareKeyboardControllerCompat keyboard, View in) {
        if (NEW) keyboard.hide(); else keyboard(in).hideSoftInputFromWindow(in.getWindowToken(), 0);
    }
    private static InputMethodManager keyboard(View v) { return (InputMethodManager) v.getContext().getSystemService(Context.INPUT_METHOD_SERVICE); }
    public static void setOutlineProvider(View v, ViewOutlineProvider p) { if (NEW) v.setOutlineProvider(p); else if (CLIPS.containsKey(v)) v.invalidate(); }
    public static void invalidateOutline(View v) { if (NEW) v.invalidateOutline(); }
    public static void requestApplyInsets(View v) { if (NEW) v.requestApplyInsets(); else v.requestFitSystemWindows(); }
    public static boolean isNestedScrollingEnabled(View v) { return NEW && v.isNestedScrollingEnabled(); }
    public static boolean isTransitionGroup(ViewGroup v) { return NEW && v.isTransitionGroup(); }
    public static void setTransitionGroup(ViewGroup v, boolean g) { if (NEW) v.setTransitionGroup(g); }

    public static void drawArc(Canvas c, float l, float t, float r, float b, float from, float sweep, boolean center, Paint p) {
        if (NEW) c.drawArc(l, t, r, b, from, sweep, center, p); else c.drawArc(new RectF(l, t, r, b), from, sweep, center, p); }
    public static void drawOval(Canvas c, float l, float t, float r, float b, Paint p) {
        if (NEW) c.drawOval(l, t, r, b, p); else c.drawOval(new RectF(l, t, r, b), p); }
    public static void drawRoundRect(Canvas c, float l, float t, float r, float b, float x, float y, Paint p) {
        if (NEW) c.drawRoundRect(l, t, r, b, x, y, p); else c.drawRoundRect(new RectF(l, t, r, b), x, y, p); }
    public static int saveLayer(Canvas c, float l, float t, float r, float b, Paint p) { return NEW ? c.saveLayer(l, t, r, b, p) : c.saveLayer(l, t, r, b, p, ALL); }
    public static int saveLayer(Canvas c, RectF r, Paint p) { return NEW ? c.saveLayer(r, p) : c.saveLayer(r, p, ALL); }
    public static int saveLayerAlpha(Canvas c, float l, float t, float r, float b, int a) { return NEW ? c.saveLayerAlpha(l, t, r, b, a) : c.saveLayerAlpha(l, t, r, b, a, ALL); }
    public static int saveLayerAlpha(Canvas c, RectF r, int a) { return NEW ? c.saveLayerAlpha(r, a) : c.saveLayerAlpha(r, a, ALL); }
    /** "No" makes Compose clip by the path itself, and not by an outline that isn't there. */
    public static boolean isConvex(Path p) { return NEW && p.isConvex(); }

    public static float getLetterSpacing(TextPaint p) { return NEW ? p.getLetterSpacing() : 0; }
    public static void setLetterSpacing(TextPaint p, float s) { if (NEW) p.setLetterSpacing(s); }
    public static void setFontFeatureSettings(TextPaint p, String s) { if (NEW) p.setFontFeatureSettings(s); }

    public static Drawable getDrawable(Resources r, int id, Resources.Theme t) { return NEW ? r.getDrawable(id, t) : r.getDrawable(id); }
    public static int getChangingConfigurations(TypedArray a) { return NEW ? a.getChangingConfigurations() : 0; }
    public static void onPull(EdgeEffect e, float by, float at) { if (NEW) e.onPull(by, at); else e.onPull(by); }
    public static void setColor(EdgeEffect e, int c) { if (NEW) e.setColor(c); }
    public static boolean supportsSource(InputDevice d, int s) { return NEW ? d.supportsSource(s) : (d.getSources() & s) == s; }
    /** What Map itself does there, word for word. */
    public static Object getOrDefault(java.util.Map<?, ?> m, Object k, Object other) { Object v = m.get(k); return v != null || m.containsKey(k) ? v : other; }
    public static String getScript(Locale l) { return NEW ? l.getScript() : ""; }
    public static String toLanguageTag(Locale l) {
        if (NEW) return l.toLanguageTag();
        String lang = l.getLanguage(); // the old codes, as Android writes them
        lang = lang.equals("iw") ? "he" : lang.equals("in") ? "id" : lang.equals("ji") ? "yi" : lang.isEmpty() ? "und" : lang;
        return l.getCountry().isEmpty() ? lang : lang + "-" + l.getCountry();
    }
}
