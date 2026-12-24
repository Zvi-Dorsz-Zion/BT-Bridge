// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.Gravity;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** תמונה במסך מלא, עם כפתורים גדולים למטה (למשל "שמירה" או "מחיקה"). לחיצה על התמונה סוגרת. */
final class Viewer {
    private Viewer() { }

    static final class Action {
        final int glyph;
        final String label;
        final int color;
        final Runnable run;

        Action(int glyph, String label, int color, Runnable run) { this.glyph = glyph; this.label = label; this.color = color; this.run = run; }
    }

    static void image(Activity a, File f, Action... actions) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 1600) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o2);
        if (b == null) return;
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout root = new Pull(a, true, d::dismiss);   // החלקה למטה או למעלה סוגרת
        root.setBackgroundColor(0xFF000000);
        ImageView iv = new ImageView(a);
        iv.setImageBitmap(b);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setOnClickListener(v -> d.dismiss());
        root.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        // סגירה (למעלה)
        Glyph close = Th.iconButton(a, Glyph.CLOSE, 0xFFFFFFFF, v -> d.dismiss());
        close.setBackgroundDrawable(Th.round(0x66000000, Th.dp(a, 24)));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Th.dp(a, 48), Th.dp(a, 48), Gravity.TOP | Gravity.RIGHT);
        cp.setMargins(Th.dp(a, 12), Th.dp(a, 12), Th.dp(a, 12), 0);
        root.addView(close, cp);
        if (actions.length > 0) {
            LinearLayout bar = Th.row(a);
            bar.setGravity(Gravity.CENTER);
            bar.setPadding(Th.dp(a, 12), Th.dp(a, 12), Th.dp(a, 12), Th.dp(a, 20));
            for (Action ac : actions) bar.addView(button(a, ac, d));
            root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        }
        d.setContentView(root);
        d.show();
    }

    /** כפתור גלולה כהה עם אייקון וטקסט (מעל תמונה או סרטון). */
    static LinearLayout button(Activity a, Action ac, Dialog close) {
        LinearLayout btn = Th.row(a);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Th.dp(a, 18), 0, Th.dp(a, 20), 0);
        btn.setBackgroundDrawable(Th.press(Th.round(0xAA202124, Th.dp(a, 24)), Th.round(0xFF3C4043, Th.dp(a, 24))));
        btn.addView(new Glyph(a, ac.glyph, ac.color), Th.lp(Th.dp(a, 22), Th.dp(a, 22)));
        TextView t = Th.text(a, ac.label, 15, ac.color, true);
        t.setPadding(Th.dp(a, 8), 0, 0, 0);
        btn.addView(t);
        btn.setOnClickListener(v -> { if (close != null) close.dismiss(); ac.run.run(); });
        LinearLayout.LayoutParams lp = Th.lp(-2, Th.dp(a, 48));
        lp.setMargins(Th.dp(a, 6), 0, Th.dp(a, 6), 0);
        btn.setLayoutParams(lp);
        return btn;
    }
}
