package com.btbridge.web;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.webkit.WebView;

/**
 * Tells when the finger pulls the page down from its top. A list or a map inside the page that uses the movement itself doesn't count.
 * The same as PullWebView in the bridge (FastWeb.kt).
 */
class PullView extends WebView {
    interface OnPull {
        /** How far (pixels), and whether the finger was just lifted there. */
        void pulled(float px, boolean up);
    }

    OnPull onPull;
    private float startY;
    private boolean fromTop, pulling;

    PullView(Context c) { super(c); }

    @Override
    protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
        super.onOverScrolled(x, y, clampedX, clampedY);
        // The page has nothing left to scroll that way, and didn't take the movement.
        if (fromTop && clampedY && y == 0) pulling = true;
    }

    private void tell(float px, boolean up) { if (pulling && onPull != null) onPull.pulled(Math.max(0, px), up); }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: startY = e.getY(); fromTop = getScrollY() == 0; pulling = false; break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL: tell(0, false); fromTop = pulling = false; break;
            case MotionEvent.ACTION_MOVE: tell(e.getY() - startY, false); break;
            case MotionEvent.ACTION_UP: tell(e.getY() - startY, true); pulling = false; break;
        }
        return super.onTouchEvent(e);
    }
}
