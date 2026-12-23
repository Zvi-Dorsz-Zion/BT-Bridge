package com.btbridge.mail;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ListView;

/** רשימה עם משיכה לרענון והחלקה לצד, כמו בג'ימייל. שורה שאפשר להחליק היא {@link RowView}. */
@SuppressLint("ViewConstructor")
final class MailList extends ListView {
    interface Moves {
        void refresh();
        /** אפשר להחליק את השורה הזו. */
        boolean swipes(View row);
        void swiped(View row);
        /** הרשימה נגללה: למטה (dy חיובי) או למעלה. */
        void scrolled(int dy);
    }

    private final Moves moves;
    private final int slop;
    private float x0, y0, lastY;
    private RowView swiping;
    private boolean pulling, cancelled;
    private float pull;
    private boolean busy;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();

    MailList(Context c, Moves m) {
        super(c);
        moves = m;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setDivider(null);
        setSelector(android.R.color.transparent);
        setClipToPadding(false);
        setVerticalScrollBarEnabled(false);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
    }

    void setBusy(boolean on) { busy = on; if (!on) pull = 0; invalidate(); }

    private boolean atTop() { return getChildCount() == 0 || getFirstVisiblePosition() == 0 && getChildAt(0).getTop() >= getPaddingTop(); }

    private RowView rowAt(float y) {
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (y >= v.getTop() && y < v.getBottom()) return v instanceof RowView ? (RowView) v : null;
        }
        return null;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = x; y0 = lastY = y;
                swiping = null;
                pulling = cancelled = false;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - x0, dy = y - y0;
                if (swiping == null && !pulling && e.getPointerCount() == 1) {
                    if (Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.8f) {
                        RowView r = rowAt(y0);
                        if (r != null && moves.swipes(r)) { swiping = r; stop(e); }
                    } else if (dy > slop && dy > Math.abs(dx) && atTop() && !busy) { pulling = true; y0 = y; stop(e); }
                }
                if (swiping != null) { swiping.slide(dx); return true; }
                if (pulling) { pull = Math.max(0, (y - y0) * .5f); invalidate(); return true; }
                int d = (int) (lastY - y);
                if (d != 0) moves.scrolled(d);
                lastY = y;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (swiping != null) { drop(swiping, e.getActionMasked() == MotionEvent.ACTION_UP); swiping = null; return true; }
                if (pulling) {
                    pulling = false;
                    if (pull > Ui.dp(getContext(), 56) && e.getActionMasked() == MotionEvent.ACTION_UP) { busy = true; moves.refresh(); }
                    pull = 0;
                    invalidate();
                    return true;
                }
                break;
        }
        return super.dispatchTouchEvent(e);
    }

    /** מכאן התנועה שלנו: השורה שמתחת לאצבע לא תיחשב לחוצה. */
    private void stop(MotionEvent e) {
        if (cancelled) return;
        cancelled = true;
        MotionEvent c = MotionEvent.obtain(e);
        c.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(c);
        c.recycle();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
    }

    private void drop(RowView r, boolean up) {
        float at = r.front.getTranslationX();
        boolean go = up && Math.abs(at) > r.getWidth() * .35f;
        r.front.animate().translationX(go ? Math.signum(at) * r.getWidth() : 0).setDuration(180).setListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                r.front.animate().setListener(null);
                if (go) close(r); else r.slide(0);
            }
        });
    }

    private void close(RowView r) {
        int h = r.getHeight();
        android.animation.ValueAnimator v = android.animation.ValueAnimator.ofInt(h, 1).setDuration(140);
        ViewGroup.LayoutParams p = r.getLayoutParams();
        v.addUpdateListener(a -> { p.height = (Integer) a.getAnimatedValue(); r.setLayoutParams(p); });
        v.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                moves.swiped(r);
                p.height = Ui.WRAP;
                r.setLayoutParams(p);
                r.slide(0);
            }
        });
        v.start();
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (pull <= 0 && !busy) return;
        Context x = getContext();
        float r = Ui.dp(x, 20), y = getPaddingTop() + (busy ? Ui.dp(x, 40) : Math.min(pull, Ui.dp(x, 72)) - r), cx = getWidth() / 2f;
        disc.setColor(Ui.dark ? 0xFF333537 : 0xFFFFFFFF);
        disc.setShadowLayer(Ui.dp(x, 3), 0, Ui.dp(x, 1), 0x40000000);
        c.drawCircle(cx, y, r, disc);
        ring.setColor(Ui.ACCENT);
        ring.setStrokeWidth(Ui.dp(x, 2.5f));
        float q = r * .5f;
        arc.set(cx - q, y - q, cx + q, y + q);
        float turn = busy ? (System.currentTimeMillis() % 1000) * .36f : pull * 2;
        c.drawArc(arc, turn, busy ? 270 : Math.min(300, pull * 2.2f), false, ring);
        if (busy) postInvalidateOnAnimation();
    }
}
