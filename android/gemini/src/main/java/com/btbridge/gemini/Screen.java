package com.btbridge.gemini;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;

import java.util.Locale;

/** הבסיס של כל המסכים: תמיד בעברית, מימין לשמאל, ובצבעים שנבחרו. גם חלונות ותפריטים שאנדרואיד מצייר. */
abstract class Screen extends Activity {
    @Override
    protected void attachBaseContext(Context c) {
        Configuration f = new Configuration(c.getResources().getConfiguration());
        f.setLocale(new Locale("iw", "IL"));
        super.attachBaseContext(c.createConfigurationContext(f));
    }

    @Override
    protected void onCreate(Bundle b) {
        Ui.load(this);
        setTheme(Ui.dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(b);
    }
}
