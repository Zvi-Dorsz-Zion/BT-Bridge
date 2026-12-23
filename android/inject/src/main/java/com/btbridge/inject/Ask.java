package com.btbridge.inject;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Nothing is seen of it. It opens the bridge's approval screen, which has to know which app is asking, and waits for the answer. */
public final class Ask extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return;
        try { startActivityForResult(Way.approval(this), 1); } catch (RuntimeException e) { Way.answered(); finish(); }
    }

    @Override
    protected void onActivityResult(int ask, int result, Intent data) {
        Way.answered();
        finish();
    }
}
