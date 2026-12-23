// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;

import com.btbridge.chat.Model.Msg;

/**
 * סרטון במסך מלא: אותו נגן כמו בצ'אט (ChatVideo), על כל המסך.
 * מהצ'אט — ממשיך מהמקום שהיה, ובחזרה הצ'אט ממשיך מהמקום שהגיעו אליו כאן.
 * מה"שמורים" — מנגן מהקובץ שבנגן, בלי חיבור.
 */
public final class VideoActivity extends Activity {
    static final int REQ = 7301;

    private ChatVideo video;
    private LinearLayout top;
    private String gid, id, title, sid;
    private int idx;

    static void open(Activity a, String gid, Msg m, int i, String chatTitle, int pos, boolean play) {
        JSONObject at = m.a == null ? null : m.a.optJSONObject(i);
        if (at == null) return;
        Intent in = new Intent(a, VideoActivity.class)
                .putExtra("g", gid).putExtra("id", m.id).putExtra("i", i)
                .putExtra("k", at.optString("k")).putExtra("ct", at.optString("ct"))
                .putExtra("w", at.optInt("w")).putExtra("h", at.optInt("h"))
                .putExtra("pos", pos).putExtra("play", play)
                .putExtra("title", (m.me ? "את/ה" : Store.get(a).userName(m.s)) + (chatTitle != null && chatTitle.length() > 0 ? " · " + chatTitle : ""));
        a.startActivityForResult(in, REQ);
        a.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    static void openSaved(Activity a, Saved.Item it) {
        File th = Saved.thumb(a, it);
        a.startActivity(new Intent(a, VideoActivity.class).putExtra("file", Saved.file(a, it).getPath())
                .putExtra("thumb", th != null ? th.getPath() : "")
                .putExtra("title", it.s + (it.n.length() > 0 ? " · " + it.n : "")).putExtra("sid", it.id).putExtra("i", it.i)
                .putExtra("play", true));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Th.load(this);
        Intent in = getIntent();
        String file = in.getStringExtra("file");
        gid = in.getStringExtra("g");
        id = in.getStringExtra("id");
        sid = in.getStringExtra("sid");
        idx = in.getIntExtra("i", 0);
        title = in.getStringExtra("title");
        if (title == null) title = "";
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 21) { getWindow().setStatusBarColor(0xFF000000); getWindow().setNavigationBarColor(0xFF000000); }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        video = new ChatVideo(this, true);
        video.host = new ChatVideo.Host() {
            @Override
            void fullscreen(ChatVideo v) { finish(); }

            @Override
            void controlsShown(boolean shown) {
                top.animate().alpha(shown ? 1f : 0f).setDuration(180).start();
                for (int i = 0; i < top.getChildCount(); i++) top.getChildAt(i).setClickable(shown);
            }
        };
        int w = in.getIntExtra("w", 0), h = in.getIntExtra("h", 0);
        File thumbFile;
        if (file != null) {
            video.setLocal(new File(file), w, h);
            String t = in.getStringExtra("thumb");
            thumbFile = t != null && t.length() > 0 ? new File(t) : null;
        } else {
            video.setSource(id, idx, in.getStringExtra("k"), in.getStringExtra("ct"), w, h);
            thumbFile = Pics.imageFile(this, id, idx);
        }
        Bitmap tb = thumbFile != null && thumbFile.exists() ? BitmapFactory.decodeFile(thumbFile.getPath()) : null;
        if (tb != null) video.setThumb(tb);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1));

        // למעלה: סגירה, מי שלח, ושמירה / מחיקה
        top = Th.row(this);
        top.setPadding(Th.dp(this, 4), Th.dp(this, 8), Th.dp(this, 8), Th.dp(this, 16));
        top.setBackgroundDrawable(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x99000000, 0x00000000}));
        top.addView(Th.iconButton(this, Glyph.CLOSE, 0xFFFFFFFF, v -> finish()));
        TextView tt = Th.text(this, title, 15, 0xFFFFFFFF, false);
        tt.setSingleLine(true);
        tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(tt, Th.lp(0, -2, 1));
        if (file != null) top.addView(Viewer.button(this, new Viewer.Action(Glyph.DELETE, "מחיקה", 0xFFFFFFFF, this::confirmDelete), null));
        else top.addView(Viewer.button(this, new Viewer.Action(Glyph.DOWNLOAD, "שמירה", 0xFFFFFFFF, this::save), null));
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        setContentView(root);
        if (file != null && !new File(file).exists()) { Toast.makeText(this, "הקובץ לא נמצא", Toast.LENGTH_SHORT).show(); finish(); return; }
        video.resumeAt(in.getIntExtra("pos", 0), in.getBooleanExtra("play", false));
    }

    private void save() {
        Msg m = null;
        if (gid != null) for (Msg x : Store.get(this).snapshot(gid)) if (x.id.equals(id)) m = x;
        if (m == null || m.del) { Toast.makeText(this, "ההודעה לא נמצאה", Toast.LENGTH_SHORT).show(); return; }
        Model.Chat c = Store.get(this).chat(gid);
        Saved.save(this, m, idx, c != null ? Store.get(this).title(c) : "");
    }

    private void confirmDelete() {
        Sheet s = Sheet.create(this, "למחוק מה\"שמורים\"?");
        s.text("הסרטון יימחק מהטלפון. ההודעה בגוגל צ'אט לא משתנה.");
        s.item(Glyph.DELETE, "מחיקה", Th.RED, false, () -> {
            for (Saved.Item it : Saved.list(this))
                if (it.id.equals(sid) && it.i == idx) { video.release(); Saved.remove(this, it); }
            Toast.makeText(this, "נמחק", Toast.LENGTH_SHORT).show();
            finish();
        });
        s.item(-1, "ביטול", null);
        s.show();
    }

    @Override
    public void finish() {
        // הצ'אט ממשיך מהמקום שהגיעו אליו כאן
        if (video != null && id != null) {
            boolean play = video.isPlaying();
            setResult(RESULT_OK, new Intent().putExtra("key", video.key()).putExtra("pos", video.position()).putExtra("play", play));
            video.handOff();
        }
        super.finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (video != null && !isFinishing()) video.pause();
    }

    @Override
    protected void onDestroy() {
        if (video != null) video.release();
        super.onDestroy();
    }
}
