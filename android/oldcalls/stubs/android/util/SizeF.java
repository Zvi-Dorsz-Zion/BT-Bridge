package android.util;
/** Only for Android 4.4: asked about ("is it a SizeF?"), and nothing there makes one. */
public final class SizeF {
    private final float w, h;
    public SizeF(float w, float h) { this.w = w; this.h = h; }
    public float getWidth() { return w; }
    public float getHeight() { return h; }
}
