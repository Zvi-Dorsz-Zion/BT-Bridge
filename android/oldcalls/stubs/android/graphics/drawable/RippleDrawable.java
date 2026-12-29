package android.graphics.drawable;
import android.content.res.ColorStateList;
import android.graphics.*;
/** Only for Android 4.4: the same color as the ripple, all at once and not as a growing circle. */
public class RippleDrawable extends LayerDrawable {
    private ColorStateList color; private boolean on; private final Paint p = new Paint();
    public RippleDrawable(ColorStateList c, Drawable content, Drawable mask) { super(new Drawable[0]); color = c; }
    public void setColor(ColorStateList c) { color = c; invalidateSelf(); }
    public void setHotspot(float x, float y) {}
    public void setHotspotBounds(int l, int t, int r, int b) {}
    public Rect getDirtyBounds() { return getBounds(); }
    public void setRadius(int r) {}
    public boolean isStateful() { return true; }
    protected boolean onStateChange(int[] s) {
        boolean now = false; for (int x : s) if (x == android.R.attr.state_pressed) now = true;
        if (now == on) return false; on = now; invalidateSelf(); return true;
    }
    public void draw(Canvas c) { if (!on) return; p.setColor(color.getColorForState(getState(), color.getDefaultColor())); c.drawRect(getBounds(), p); }
}
