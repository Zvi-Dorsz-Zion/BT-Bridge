package com.btbridge.gemini;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ScrollView;

/** תפריט צד שנפתח מימין, בלחיצה או בהחלקה מהקצה. */
@SuppressLint("ViewConstructor")
final class Drawer extends FrameLayout {
    final ScrollView panel;
    private final View shade;
    private final int slop;
    private float x0, y0, from;
    private boolean dragging, open;

    Drawer(Context c, View content) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        addView(content, new LayoutParams(Ui.MATCH, Ui.MATCH));
        shade = new View(c);
        shade.setBackgroundColor(0x66000000);
        shade.setVisibility(GONE);
        shade.setOnClickListener(v -> set(false));
        addView(shade, new LayoutParams(Ui.MATCH, Ui.MATCH));
        panel = new ScrollView(c);
        panel.setVerticalScrollBarEnabled(false);
        panel.setBackgroundColor(Ui.PANEL);
        panel.setClickable(true);
        panel.setVisibility(INVISIBLE);
        addView(panel, new LayoutParams(width(), Ui.MATCH, Gravity.RIGHT));
    }

    private int width() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return Math.min(Ui.dp(getContext(), 320), w - Ui.dp(getContext(), Ui.narrow(getContext()) ? 36 : 56));
    }

    boolean isOpen() { return open; }

    void set(boolean on) {
        if (on && !open) { panel.getLayoutParams().width = width(); panel.requestLayout(); if (panel.getVisibility() != VISIBLE) at(0); }
        panel.setVisibility(VISIBLE);
        open = on;
        float to = on ? 1 : 0;
        panel.animate().translationX(on ? 0 : width()).setDuration(220).withEndAction(() -> { if (!open) at(0); }).start();
        shade.setVisibility(VISIBLE);
        shade.animate().alpha(to).setDuration(220).start();
    }

    /** כמה הוא פתוח, 0 עד 1. */
    private void at(float f) {
        panel.setTranslationX(width() * (1 - f));
        shade.setAlpha(f);
        panel.setVisibility(f <= 0 ? INVISIBLE : VISIBLE);
        shade.setVisibility(f <= 0 ? GONE : VISIBLE);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = e.getX(); y0 = e.getY();
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - x0, dy = e.getY() - y0;
                if (Math.abs(dx) < slop || Math.abs(dx) < Math.abs(dy) * 1.5f) break;
                boolean edge = x0 > getWidth() - Ui.dp(getContext(), 24);
                if (open ? dx > 0 : edge && dx < 0) { dragging = true; from = open ? 1 : 0; return true; }
            }
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!dragging) return false;
        float f = Math.max(0, Math.min(1, from - (e.getX() - x0) / width()));
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE) at(f);
        else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) { dragging = false; open = f > .5f; set(open); }
        return true;
    }
}
