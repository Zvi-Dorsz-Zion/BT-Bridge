package android.graphics;
/** Only for Android 4.4, where there are no outlines: kept, and never drawn. */
public final class Outline {
    private boolean empty = true; private float alpha;
    public Outline() {}
    public Outline(Outline o) { set(o); }
    public void set(Outline o) { empty = o.empty; alpha = o.alpha; }
    public void setEmpty() { empty = true; alpha = 0; }
    public boolean isEmpty() { return empty; }
    public boolean canClip() { return false; }
    public void setAlpha(float a) { alpha = a; }
    public float getAlpha() { return alpha; }
    public void setRect(int l, int t, int r, int b) { empty = false; }
    public void setRect(Rect r) { empty = false; }
    public void setRoundRect(int l, int t, int r, int b, float x) { empty = false; }
    public void setRoundRect(Rect r, float x) { empty = false; }
    public void setOval(int l, int t, int r, int b) { empty = false; }
    public void setOval(Rect r) { empty = false; }
    public void setConvexPath(Path p) { empty = false; }
    public void offset(int x, int y) {}
}
