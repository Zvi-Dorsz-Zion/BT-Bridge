// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/**
 * נגן הסרטונים, בעיצוב של הנגן בגוגל צ'אט: התמונה המקדימה, ולמטה סרגל זמן, כפתור ניגון לבן,
 * ומימין קול ומסך מלא. למעלה משמאל: שמירה. מנגן בתוך הצ'אט, או במסך מלא (VideoActivity).
 * הסרטון לא יורד עד שלוחצים על ניגון, ואז מגיע מהמחשב בחלקים ומתחיל לרוץ לפני שהכול ירד.
 */
final class ChatVideo extends FrameLayout implements Vid.Listener, TextureView.SurfaceTextureListener {

    /** מה שהמסך שמסביב עושה בלחיצות. */
    abstract static class Host {
        void started(ChatVideo v) { }
        void fullscreen(ChatVideo v) { }
        void download(ChatVideo v) { }
        void longPress(ChatVideo v) { }
        void controlsShown(boolean shown) { }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int PANEL = 0x99202124;

    final boolean full;
    Host host;
    String id = "", k = "", ct = "";
    int idx, vw, vh;
    private File local;
    private Vid.Entry entry;
    private VidSource src;
    private boolean watching;
    private MediaPlayer mp;
    private boolean prepared, wantPlay, rendered, buffering, released, muted;
    private int startAt, lastPos, duration;
    private String err = "";

    private final ImageView thumb;
    private TextureView tv;
    private SurfaceTexture savedTex;
    private Surface surface;
    private final View shade;
    private final LinearLayout controls;
    private final SeekView seek;
    private final Glyph playIcon, volIcon;
    private final TextView time, status;
    private final View dl;
    private boolean shown = true;
    private final Path clip = new Path();
    private float[] radii;

    ChatVideo(Context c, boolean full) {
        super(c);
        this.full = full;
        if (Build.VERSION.SDK_INT >= 17) setLayoutDirection(LAYOUT_DIRECTION_LTR);   // כמו כל נגן: הזמן משמאל לימין
        setBackgroundColor(0xFF000000);

        thumb = new ImageView(c);
        thumb.setScaleType(full ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        addView(thumb, new LayoutParams(-1, -1));

        shade = new View(c);
        shade.setBackgroundDrawable(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0x99000000, 0x00000000}));
        addView(shade, new LayoutParams(-1, dp(full ? 140 : 96), Gravity.BOTTOM));

        // מצב (טוען / שגיאה) באמצע
        status = Th.center(Th.text(c, "", 13.5f, 0xFFFFFFFF, false));
        status.setPadding(dp(14), dp(6), dp(14), dp(6));
        status.setBackgroundDrawable(Th.round(PANEL, dp(16)));
        status.setVisibility(GONE);
        addView(status, new LayoutParams(-2, -2, Gravity.CENTER));

        // למעלה משמאל: שמירה (רק בתוך הצ'אט; במסך מלא יש כפתור למעלה)
        FrameLayout d = new FrameLayout(c);
        d.setBackgroundDrawable(Th.press(Th.round(PANEL, dp(12)), Th.round(0xCC3C4043, dp(12))));
        d.addView(new Glyph(c, Glyph.DOWNLOAD, 0xFFFFFFFF), new LayoutParams(dp(22), dp(22), Gravity.CENTER));
        d.setOnClickListener(v -> { if (host != null) host.download(this); });
        d.setContentDescription("שמירה");
        LayoutParams dlp = new LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.LEFT);
        dlp.setMargins(dp(10), dp(10), 0, 0);
        dl = d;
        if (!full) addView(d, dlp);

        // למטה: סרגל זמן, ומתחתיו ניגון + זמן משמאל, קול + מסך מלא מימין
        controls = new LinearLayout(c);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(10), 0, dp(10), dp(full ? 18 : 10));
        seek = new SeekView(c);
        controls.addView(seek, new LinearLayout.LayoutParams(-1, dp(28)));
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout pp = new FrameLayout(c);
        pp.setBackgroundDrawable(Th.press(Th.round(0xFFFFFFFF, dp(20)), Th.round(0xFFE3E3E3, dp(20))));
        playIcon = new Glyph(c, Glyph.PLAY, 0xFF1F1F1F);
        pp.addView(playIcon, new LayoutParams(dp(20), dp(20), Gravity.CENTER));
        pp.setOnClickListener(v -> togglePlay());
        pp.setContentDescription("ניגון");
        row.addView(pp, new LinearLayout.LayoutParams(dp(full ? 72 : 64), dp(40)));

        time = Th.text(c, "", 12.5f, 0xFFFFFFFF, false);
        time.setShadowLayer(dp(2), 0, 0, 0x99000000);
        time.setPadding(dp(10), 0, dp(6), 0);
        time.setSingleLine(true);
        row.addView(time, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout right = new LinearLayout(c);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setBackgroundDrawable(Th.round(PANEL, dp(12)));
        FrameLayout vb = iconButton(c, Glyph.VOLUME);
        volIcon = (Glyph) vb.getChildAt(0);
        vb.setOnClickListener(v -> toggleMute());
        vb.setContentDescription("קול");
        right.addView(vb, new LinearLayout.LayoutParams(dp(44), dp(40)));
        FrameLayout fb = iconButton(c, full ? Glyph.FULLSCREEN_EXIT : Glyph.FULLSCREEN);
        fb.setOnClickListener(v -> { if (host != null) host.fullscreen(this); });
        fb.setContentDescription(full ? "יציאה ממסך מלא" : "מסך מלא");
        right.addView(fb, new LinearLayout.LayoutParams(dp(44), dp(40)));
        row.addView(right, new LinearLayout.LayoutParams(-2, -2));
        controls.addView(row, new LinearLayout.LayoutParams(-1, -2));
        addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));

        setOnClickListener(v -> {
            if (mp == null && !wantPlay) { togglePlay(); return; }
            if (shown && isPlaying()) showControls(false);
            else { showControls(true); hideLater(); }
        });
        setOnLongClickListener(v -> { if (host != null) host.longPress(this); return host != null; });
        update();
    }

    private FrameLayout iconButton(Context c, int glyph) {
        FrameLayout b = new FrameLayout(c);
        b.setBackgroundDrawable(Th.press(new android.graphics.drawable.ColorDrawable(0), Th.round(0x33FFFFFF, dp(12))));
        b.addView(new Glyph(c, glyph, 0xFFFFFFFF), new LayoutParams(dp(22), dp(22), Gravity.CENTER));
        return b;
    }

    private int dp(float v) { return Th.dp(getContext(), v); }

    // ---------------------------------------------------------------- מקור

    /** סרטון מהודעה. אם זה אותו סרטון — לא משנה כלום (הנגן ממשיך). */
    void setSource(String id, int i, String k, String ct, int w, int h) {
        if (id.equals(this.id) && i == idx) return;
        releasePlayer();
        stopWatching();
        this.id = id; this.idx = i; this.k = k == null ? "" : k; this.ct = ct == null ? "" : ct;
        vw = w; vh = h;
        local = null; entry = null;
        wantPlay = false; startAt = 0; lastPos = 0; duration = 0; err = "";
        update();
    }

    /** קובץ שכבר בנגן (שמורים). */
    void setLocal(File f, int w, int h) {
        releasePlayer();
        stopWatching();
        local = f; vw = w; vh = h;
        update();
    }

    void setThumb(Bitmap b) {
        thumb.setImageBitmap(b);
        if (b != null && vw <= 0) { vw = b.getWidth(); vh = b.getHeight(); }
    }

    /** פינות מעוגלות: שמאל-עליון, ימין-עליון, ימין-תחתון, שמאל-תחתון. */
    void setCorners(float tl, float tr, float br, float bl) {
        radii = new float[]{tl, tl, tr, tr, br, br, bl, bl};
        invalidate();
    }

    String key() { return id + "#" + idx; }

    // ---------------------------------------------------------------- ניגון

    boolean isPlaying() {
        try { return mp != null && prepared && mp.isPlaying(); } catch (Exception e) { return false; }
    }

    int position() {
        try { if (mp != null && prepared) lastPos = mp.getCurrentPosition(); } catch (Exception ignored) { }
        return lastPos;
    }

    void togglePlay() {
        if (mp != null && prepared) {
            try {
                if (mp.isPlaying()) { mp.pause(); wantPlay = false; }
                else { mp.start(); wantPlay = true; hideLater(); }
            } catch (Exception ignored) { }
            update();
            return;
        }
        if (wantPlay && mp != null) return;    // כבר מתחיל
        wantPlay = true;
        begin();
    }

    void pause() {
        wantPlay = false;
        try { if (mp != null && prepared && mp.isPlaying()) mp.pause(); } catch (Exception ignored) { }
        position();
        update();
    }

    /** מעבר למסך מלא: עוצרים ומשחררים את הנגן כאן (המקום נשמר). */
    void handOff() {
        position();
        wantPlay = false;
        releasePlayer();
        update();
    }

    /** ממשיכים ממקום מסוים (חזרה ממסך מלא, או פתיחת מסך מלא). */
    void resumeAt(int pos, boolean play) {
        startAt = Math.max(0, pos);
        lastPos = startAt;
        wantPlay = play;
        if (play || mp == null) begin();
        update();
    }

    private void begin() {
        if (released) return;
        err = "";
        if (host != null) host.started(this);
        ensureTexture();
        if (local == null) {
            File done = Vid.completeFile(getContext(), id, idx);
            if (entry == null) entry = Vid.get(getContext(), id, idx, k, ct);
            if (!watching) {
                if (done == null && !ChatLink.connected()) {
                    err = "אין חיבור למחשב";
                    wantPlay = false;
                    update();
                    return;
                }
                Vid.addListener(this);
                Vid.watch(getContext(), entry);
                watching = true;
            } else if (entry.err.length() > 0 || !entry.complete()) Vid.start(getContext(), entry);   // ניסיון נוסף
        }
        maybeStart();
        update();
    }

    private void ensureTexture() {
        if (tv != null) return;
        tv = new TextureView(getContext());
        tv.setSurfaceTextureListener(this);
        addView(tv, 1, new LayoutParams(-1, -1));
    }

    /** מתחילים כשיש משטח, ויש קובץ מלא או (אנדרואיד 6 ומעלה) מספיק מידע לסטרימינג. */
    private void maybeStart() {
        if (mp != null || released || surface == null) return;
        try {
            MediaPlayer p = new MediaPlayer();
            if (local != null) p.setDataSource(local.getPath());
            else if (entry != null && entry.complete() && entry.file.exists()) p.setDataSource(entry.file.getPath());
            else if (entry != null && entry.size > 0 && Build.VERSION.SDK_INT >= 23) { src = new VidSource(entry); p.setDataSource(src); }
            else { p.release(); return; }
            mp = p;
            prepared = false; rendered = false; buffering = false;
            p.setSurface(surface);
            p.setScreenOnWhilePlaying(true);
            if (muted) p.setVolume(0, 0);
            p.setOnPreparedListener(x -> {
                if (x != mp) return;
                prepared = true;
                duration = Math.max(0, x.getDuration());
                if (startAt > 0) { try { x.seekTo(startAt); } catch (Exception ignored) { } startAt = 0; }
                if (wantPlay) { x.start(); hideLater(); }
                update();
            });
            p.setOnVideoSizeChangedListener((x, w, h) -> { if (w > 0 && h > 0) { vw = w; vh = h; requestLayout(); } });
            p.setOnCompletionListener(x -> { wantPlay = false; lastPos = 0; showControls(true); update(); });
            p.setOnInfoListener((x, what, extra) -> {
                if (what == 3) rendered = true;                 // MEDIA_INFO_VIDEO_RENDERING_START
                else if (what == 701) buffering = true;          // BUFFERING_START
                else if (what == 702) buffering = false;         // BUFFERING_END
                update();
                return false;
            });
            p.setOnErrorListener((x, what, extra) -> {
                String e = entry != null ? entry.err : "";
                err = e.length() > 0 ? "הסרטון לא נטען: " + e
                        : (local != null || ChatLink.connected() ? "לא ניתן לנגן את הסרטון" : "החיבור למחשב נותק");
                position();
                startAt = lastPos;
                wantPlay = false;
                releasePlayer();
                showControls(true);
                update();
                return true;
            });
            p.prepareAsync();
        } catch (Exception e) {
            err = "לא ניתן לנגן את הסרטון";
            wantPlay = false;
            releasePlayer();
        }
        update();
    }

    private void releasePlayer() {
        MediaPlayer p = mp;
        mp = null;
        prepared = false;
        buffering = false;
        VidSource s = src;
        src = null;
        if (s != null && entry != null) {   // משחררים קריאה שמחכה לחלק מהמחשב, אחרת הסגירה נתקעת
            s.cancelled = true;
            synchronized (entry) { entry.notifyAll(); }
        }
        if (p != null) try { p.release(); } catch (Exception ignored) { }
    }

    private void stopWatching() {
        if (watching && entry != null) Vid.unwatch(entry, src);
        watching = false;
        Vid.removeListener(this);
    }

    /** סגירה סופית (יציאה מהמסך / סרטון אחר התחיל). */
    void release() {
        position();
        releasePlayer();
        stopWatching();
        released = true;
        main.removeCallbacks(hide);
        main.removeCallbacks(tick);
        if (surface != null) { surface.release(); surface = null; }
        if (savedTex != null) { savedTex.release(); savedTex = null; }
    }

    private void toggleMute() {
        muted = !muted;
        try { if (mp != null) mp.setVolume(muted ? 0 : 1, muted ? 0 : 1); } catch (Exception ignored) { }
        volIcon.setKind(muted ? Glyph.MUTE : Glyph.VOLUME);
        hideLater();
    }

    @Override
    public void videoChanged(Vid.Entry e) {
        if (e != entry || released) return;
        if (mp == null && wantPlay) maybeStart();
        update();
    }

    // ---------------------------------------------------------------- משטח הווידאו

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        if (st != savedTex) {   // משטח חדש (בפעם הראשונה, או שהקודם לא חזר)
            if (surface != null) surface.release();
            if (savedTex != null) savedTex.release();
            savedTex = st;
            surface = new Surface(st);
        }
        if (mp != null) try { mp.setSurface(surface); } catch (Exception ignored) { }
        else if (wantPlay) maybeStart();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }

    /** שומרים את המשטח גם כשהשורה יוצאת לרגע מהרשימה (רענון), כדי שהסרטון ימשיך בלי הפסקה. */
    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return released; }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) { }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (tv != null && savedTex != null && !released && tv.getSurfaceTexture() != savedTex) {
            try { tv.setSurfaceTexture(savedTex); } catch (Exception ignored) { }
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        main.removeCallbacks(tick);
        // השורה נבנתה מחדש? היא חוזרת מיד. ירדה מהמסך (גלילה)? עוצרים.
        main.postDelayed(() -> { if (!isAttachedToWindow() && !released) pause(); }, 500);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (tv == null || vw <= 0 || vh <= 0) return;
        int w = r - l, h = b - t;
        float sc = Math.min(w / (float) vw, h / (float) vh);
        int sw = Math.round(vw * sc), sh = Math.round(vh * sc);
        // בתוך הצ'אט המסגרת כבר ביחס של הסרטון: ממלאים (הבדל של כמה פיקסלים לא משאיר פסים)
        if (!full && Math.abs(sw - w) < dp(12) && Math.abs(sh - h) < dp(12)) { sw = w; sh = h; }
        int x = (w - sw) / 2, y = (h - sh) / 2;
        tv.layout(x, y, x + sw, y + sh);
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        if (radii == null) { super.dispatchDraw(c); return; }
        clip.reset();
        clip.addRoundRect(new RectF(0, 0, getWidth(), getHeight()), radii, Path.Direction.CW);
        int save = c.save();
        c.clipPath(clip);
        super.dispatchDraw(c);
        c.restoreToCount(save);
    }

    // ---------------------------------------------------------------- תצוגה

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (released) return;
            update();
            main.postDelayed(this, 500);
        }
    };

    private final Runnable hide = () -> { if (isPlaying()) showControls(false); };

    private void hideLater() {
        main.removeCallbacks(hide);
        main.postDelayed(hide, 2800);
    }

    private void showControls(boolean s) {
        if (shown == s) return;
        shown = s;
        float a = s ? 1f : 0f;
        controls.animate().alpha(a).setDuration(180).start();
        shade.animate().alpha(a).setDuration(180).start();
        if (!full) dl.animate().alpha(a).setDuration(180).start();
        controls.setEnabled(s);
        setChildrenClickable(controls, s);
        dl.setClickable(s);
        if (host != null) host.controlsShown(s);
    }

    private static void setChildrenClickable(View v, boolean c) {
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) setChildrenClickable(g.getChildAt(i), c);
        }
        if (v.hasOnClickListeners()) v.setClickable(c);
        if (v instanceof SeekView) ((SeekView) v).enabled = c;
    }

    private void update() {
        boolean playing = isPlaying();
        int pos = playing || (mp != null && prepared) ? position() : lastPos;
        int dur = duration;
        playIcon.setKind(playing ? Glyph.PAUSE : Glyph.PLAY);
        thumb.setVisibility(rendered && mp != null ? INVISIBLE : VISIBLE);
        if (!playing && !shown) showControls(true);
        time.setText(dur > 0 ? VoiceView.fmt(pos) + " / " + VoiceView.fmt(dur) : "");
        seek.set(dur, pos, buffered(dur));
        String s = "";
        if (err.length() > 0) s = err;
        else if (entry != null && wantPlay && (mp == null || !prepared || buffering)) {
            if (entry.err.length() > 0) s = "הסרטון לא נטען: " + entry.err;
            else if (entry.size < 0) s = "המחשב מכין את הסרטון…";
            else if (mp == null && Build.VERSION.SDK_INT < 23) s = "טוען את הסרטון… " + entry.percent() + "%";
            else s = "טוען… " + entry.percent() + "%";
        } else if (wantPlay && mp != null && !prepared) s = "טוען…";
        status.setText(s);
        status.setVisibility(s.length() > 0 ? VISIBLE : GONE);
    }

    private int buffered(int dur) {
        if (dur <= 0) return 0;
        if (local != null || entry == null) return dur;
        long size;
        synchronized (entry) { size = entry.size; }
        if (size <= 0) return 0;
        return (int) (dur * (entry.contiguous() / (double) size));
    }

    private void seekTo(int ms) {
        lastPos = ms;
        if (mp != null && prepared) { try { mp.seekTo(ms); } catch (Exception ignored) { } }
        else startAt = ms;
        hideLater();
        update();
    }

    /** סרגל הזמן: מסילה דקה, החלק שנוגן בלבן, ומה שכבר נטען בלבן חצי שקוף. */
    private final class SeekView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int max, progress, buffered;
        private boolean drag;
        boolean enabled = true;

        SeekView(Context c) { super(c); }

        void set(int max, int progress, int buffered) {
            if (drag) return;
            this.max = max; this.progress = progress; this.buffered = buffered;
            invalidate();
        }

        private float x0() { return dp(10); }

        private float x1() { return getWidth() - dp(10); }

        @Override
        protected void onDraw(Canvas c) {
            float y = getHeight() / 2f, a = x0(), b = x1();
            float th = dp(4);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x59FFFFFF);
            c.drawRoundRect(new RectF(a, y - th / 2, b, y + th / 2), th, th, p);
            if (max > 0) {
                float bx = a + (b - a) * Math.min(1f, buffered / (float) max);
                p.setColor(0x8CFFFFFF);
                c.drawRoundRect(new RectF(a, y - th / 2, bx, y + th / 2), th, th, p);
            }
            float px = a + (b - a) * (max > 0 ? Math.min(1f, progress / (float) max) : 0f);
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(new RectF(a, y - th / 2, px, y + th / 2), th, th, p);
            // הידית: פס לבן עומד, על עיגול כהה (כמו בגוגל צ'אט)
            p.setColor(0x99000000);
            c.drawCircle(px, y, dp(11), p);
            p.setColor(0xFFFFFFFF);
            float hw = dp(1.75f), hh = dp(8);
            c.drawRoundRect(new RectF(px - hw, y - hh, px + hw, y + hh), hw, hw, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!enabled || max <= 0) return false;
            float f = Math.max(0f, Math.min(1f, (e.getX() - x0()) / Math.max(1f, x1() - x0())));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    drag = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    main.removeCallbacks(hide);
                    // fallthrough
                case MotionEvent.ACTION_MOVE:
                    progress = (int) (f * max);
                    time.setText(VoiceView.fmt(progress) + " / " + VoiceView.fmt(max));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    drag = false;
                    seekTo((int) (f * max));
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    drag = false;
                    update();
                    return true;
            }
            return true;
        }
    }
}
