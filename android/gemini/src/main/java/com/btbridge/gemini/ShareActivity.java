package com.btbridge.gemini;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** מקבל "שתף" מאפליקציה אחרת, ומעביר למסך הראשי במשימה שלו: כך לא נפתח מסך נוסף בתוך האפליקציה האחרת. */
public final class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = new Intent(getIntent()).setClass(this, MainActivity.class);
        // הרשות לקרוא את הקובץ עוברת יחד איתו
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
        finish();
    }
}
