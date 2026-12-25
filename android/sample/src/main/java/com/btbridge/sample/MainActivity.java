package com.btbridge.sample;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.btbridge.link.BridgeException;
import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeState;
import com.btbridge.link.ComputerFile;
import com.btbridge.link.WebRequest;
import com.btbridge.link.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Every ability of the bridge, one button for each. */
public final class MainActivity extends Activity implements BridgeLink.Listener {
    private static final int APPROVE = 1, PICK = 3, FOLDER = 4;

    private interface Work { String run() throws IOException; }

    private BridgeLink link;
    private TextView state, result;
    private Button approve;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        link = BridgeLink.get(this);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(pad, pad, pad, pad);
        state = new TextView(this);
        l.addView(state);
        // The approval, and any other screen of the bridge, needs startActivityForResult, or it won't know who is asking.
        approve = button(l, "אשר בגשר בלוטוס", v -> open(link.approvalIntent()));
        button(l, "בקשה רגילה דרך המחשב", v -> run(() -> {
            try (WebResponse r = link.fetch(new WebRequest("https://example.com/"))) {
                return "תשובה " + r.status + ", ‏" + r.bytes().length + " בתים";
            }
        }));
        button(l, "מי מחובר בגיטהאב (מתוך האתר)", v -> run(() -> {
            try (WebResponse r = link.fetch(new WebRequest("https://github.com/").inside())) {
                Matcher m = Pattern.compile("name=\"user-login\" content=\"([^\"]*)\"").matcher(r.text());
                return m.find() && m.group(1).length() > 0 ? "מחובר: " + m.group(1) : "לא מחובר לגיטהאב בדפדפן שבמחשב";
            }
        }));
        button(l, "התחבר לגיטהאב בדפדפן שבמחשב", v -> open(link.loginIntent("https://github.com/login")));
        button(l, "שלח קובץ להורדות של המחשב", v -> run(() -> {
            File f = new File(getCacheDir(), "דוגמה.txt");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write("נשלח מאפליקציית הדוגמה".getBytes("UTF-8")); }
            link.sendFile(f, "דוגמה מהטלפון.txt");
            return "הקובץ הגיע למחשב";
        }));
        button(l, "בחר קובץ מהמחשב", v -> open(link.pickFileIntent(false), PICK));
        button(l, "בחר תיקייה במחשב", v -> open(link.pickFolderIntent(), FOLDER));
        button(l, "מה יש בתיקייה שנבחרה", v -> run(() -> {
            StringBuilder t = new StringBuilder();
            for (ComputerFile folder : link.folders()) {
                t.append(folder.path).append('\n');
                for (ComputerFile f : link.list(folder.path)) t.append(f.folder ? "[תיקייה] " : "").append(f.name).append('\n');
            }
            return t.length() == 0 ? "עוד לא נבחרה תיקייה" : t.toString();
        }));
        button(l, "שמור קובץ בתיקייה שנבחרה", v -> run(() -> {
            List<ComputerFile> all = link.folders();
            if (all.isEmpty()) return "עוד לא נבחרה תיקייה";
            File f = new File(getCacheDir(), "דוגמה.txt");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write("נשמר מאפליקציית הדוגמה".getBytes("UTF-8")); }
            return "נשמר: " + link.writeFile(all.get(0).path, "דוגמה מהטלפון.txt", f);
        }));
        CheckBox w = new CheckBox(this);
        w.setText("להודיע על גרסה חדשה של rrweb, גם ברקע");
        w.setChecked(getSharedPreferences("sample", MODE_PRIVATE).getBoolean(SampleApp.WATCH, false));
        w.setOnCheckedChangeListener((v, on) -> {
            getSharedPreferences("sample", MODE_PRIVATE).edit().putBoolean(SampleApp.WATCH, on).apply();
            if (on) SampleApp.watch(this); else link.unwatch(SampleApp.WATCH);
        });
        l.addView(w);
        result = new TextView(this);
        result.setPadding(0, pad, 0, 0);
        result.setTextIsSelectable(true);
        l.addView(result);
        ScrollView s = new ScrollView(this);
        s.addView(l);
        setContentView(s);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
    }

    @Override
    protected void onStart() {
        super.onStart();
        link.addListener(this);
        link.acquire(this);
        onBridgeState(link.state());
    }

    @Override
    protected void onStop() {
        link.removeListener(this);
        link.release(this);
        super.onStop();
    }

    @Override
    public void onBridgeState(BridgeState s) {
        state.setText(s.text() + (s.ready() ? (s.wifi ? " · וויפי" : " · בלוטוס") : ""));
        approve.setVisibility(s.code == BridgeState.NOT_APPROVED ? View.VISIBLE : View.GONE);
    }

    private void open(Intent i) { open(i, APPROVE); }

    private void open(Intent i, int code) {
        try { startActivityForResult(i, code); }
        catch (ActivityNotFoundException e) { result.setText(code == APPROVE ? link.state().text() : "צריך לעדכן את גשר בלוטוס בטלפון"); }
    }

    @Override
    protected void onActivityResult(int code, int ended, Intent data) {
        super.onActivityResult(code, ended, data);
        if (ended != RESULT_OK) return;
        if (code == FOLDER) result.setText("נבחרה: " + data.getStringExtra("folder"));
        if (code == PICK) run(() -> {
            long all = 0;
            for (Uri u : BridgeLink.pickedFiles(data)) try (InputStream in = getContentResolver().openInputStream(u)) {
                byte[] b = new byte[64 * 1024];
                int n;
                while ((n = in.read(b)) > 0) all += n;
            }
            return "נקראו " + all + " בתים מהמחשב";
        });
    }

    private Button button(LinearLayout l, String text, View.OnClickListener on) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(on);
        l.addView(b);
        return b;
    }

    /** Requests wait for an answer, so they are never made on the main thread. */
    private void run(Work w) {
        result.setText("רגע…");
        new Thread(() -> {
            String text;
            try { text = w.run(); }
            catch (BridgeException e) { text = e.getMessage() + " (" + e.code + ")"; }
            catch (IOException e) { text = "התשובה נקטעה: " + e.getMessage(); }
            String t = text;
            runOnUiThread(() -> result.setText(t));
        }).start();
    }
}
