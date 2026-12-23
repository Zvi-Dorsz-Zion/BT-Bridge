package com.btbridge.mail;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** עיגול צבעוני עם האות הראשונה של השולח. כשהשורה נבחרת: סימן וי. */
final class AvatarView extends View {
    private static final int[] COLORS = {0xFFDB4437, 0xFFE91E63, 0xFF9C27B0, 0xFF673AB7, 0xFF3F51B5, 0xFF4285F4, 0xFF039BE5, 0xFF0097A7, 0xFF009688, 0xFF0F9D58, 0xFF689F38, 0xFFEF6C00, 0xFFFF5722, 0xFF757575};

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Path tick = new Path();
    private String letter = "";
    private int color;
    private boolean picked;

    AvatarView(Context c) {
        super(c);
        ink.setColor(0xFFFFFFFF);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    }

    void set(String name, String mail, boolean pick) {
        String s = name == null || name.trim().isEmpty() ? mail : name;
        letter = "";
        for (int i = 0; s != null && i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) { letter = new String(Character.toChars(cp)).toUpperCase(java.util.Locale.ROOT); break; }
            i += Character.charCount(cp);
        }
        String key = mail == null || mail.isEmpty() ? s : mail.toLowerCase(java.util.Locale.ROOT);
        color = COLORS[((key == null ? 0 : key.hashCode()) & 0x7FFFFFFF) % COLORS.length];
        picked = pick;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2;
        fill.setColor(picked ? Ui.ACCENT : color);
        c.drawCircle(w / 2, h / 2, r, fill);
        if (picked) {
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(r * .18f);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setColor(Ui.ON_ACCENT);
            tick.reset();
            tick.moveTo(w / 2 - r * .42f, h / 2 + r * .02f);
            tick.lineTo(w / 2 - r * .1f, h / 2 + r * .34f);
            tick.lineTo(w / 2 + r * .44f, h / 2 - r * .3f);
            c.drawPath(tick, ink);
            return;
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(0xFFFFFFFF);
        ink.setTextSize(r * 1.05f);
        c.drawText(letter, w / 2, h / 2 - (ink.ascent() + ink.descent()) / 2, ink);
    }
}
