package android.view.inputmethod;
import android.graphics.Matrix;
/** Only for Android 4.4, where no keyboard asks where the cursor is: made, and never used. */
public final class CursorAnchorInfo {
    CursorAnchorInfo() {}
    public static final class Builder {
        public void reset() {}
        public Builder setSelectionRange(int a, int b) { return this; }
        public Builder setComposingText(int a, CharSequence s) { return this; }
        public Builder setInsertionMarkerLocation(float x, float t, float l, float b, int f) { return this; }
        public Builder addCharacterBounds(int i, float l, float t, float r, float b, int f) { return this; }
        public Builder setMatrix(Matrix m) { return this; }
        public CursorAnchorInfo build() { return new CursorAnchorInfo(); }
    }
}
