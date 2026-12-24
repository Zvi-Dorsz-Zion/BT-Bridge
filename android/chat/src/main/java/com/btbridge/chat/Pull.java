package com.btbridge.chat;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ScrollView;

/** עוטף תפריט או תמונה (הילד הראשון), וסוגר אותם בהחלקה כלפי מטה. בתמונה גם כלפי מעלה. */
final class Pull extends FrameLayout {
    private final Runnable close;
    private final boolean both;
    private final int slop;
    private ScrollView scroll;
    private float downX, downY, off;
    private boolean pulling, closing;
    private VelocityTracker speed;

    Pull(Context c, boolean both, Runnable close) {
        super(c);
        this.both = both;
        this.close = close;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    /** תוכן שנגלל: ההחלקה סוגרת רק כשהוא כבר למעלה. */
    void setScroll(ScrollView s) { scroll = s; }

    private void begin(MotionEvent e) {
        downX = e.getRawX();
        downY = e.getRawY();
        pulling = false;
        if (speed != null) speed.recycle();
        speed = VelocityTracker.obtain();
        speed.addMovement(e);
    }

    /** האם מכאן ההחלקה היא שלנו, ולא גלילה או לחיצה. */
    private boolean takes(MotionEvent e) {
        if (speed != null) speed.addMovement(e);
        if (pulling || closing) return pulling;
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        if (Math.abs(dy) <= slop || Math.abs(dy) < Math.abs(dx) * 1.3f) return false;
        if (dy < 0 ? !both : scroll != null && scroll.getScrollY() > 0) return false;
        pulling = true;
        downY = e.getRawY();
        return true;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: begin(e); return false;
            case MotionEvent.ACTION_MOVE: return takes(e);
            default: return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: begin(e); return true;
            case MotionEvent.ACTION_MOVE:
                if (takes(e)) {
                    off = e.getRawY() - downY;
                    if (!both) off = Math.max(0, off);
                    getChildAt(0).setTranslationY(off);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pulling) letGo(e.getActionMasked() == MotionEvent.ACTION_UP);
                return true;
            default: return true;
        }
    }

    private void letGo(boolean may) {
        pulling = false;
        float v = 0;
        if (speed != null) {
            speed.computeCurrentVelocity(1000);
            v = speed.getYVelocity();
            speed.recycle();
            speed = null;
        }
        View child = getChildAt(0);
        boolean fast = v * off > 0 && Math.abs(v) > Th.dp(getContext(), 700);
        if (may && off != 0 && (fast || Math.abs(off) > child.getHeight() * 0.28f)) {
            closing = true;
            child.animate().translationY(off > 0 ? getHeight() : -getHeight()).setDuration(150).withEndAction(close).start();
        } else child.animate().translationY(0).setDuration(150).start();
        off = 0;
    }
}
