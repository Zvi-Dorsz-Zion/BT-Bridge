package android.text.style;
/** Only for Android 4.4, where the reader of the screen doesn't know them. */
public class TtsSpan {
    public static class VerbatimBuilder {
        public VerbatimBuilder(String s) {}
        public TtsSpan build() { return new TtsSpan(); }
    }
}
