package android.util;
/** Only for Android 4.4: asked about ("is it a Size?"), and nothing there makes one. */
public final class Size {
    private final int w, h;
    public Size(int w, int h) { this.w = w; this.h = h; }
    public int getWidth() { return w; }
    public int getHeight() { return h; }
}
