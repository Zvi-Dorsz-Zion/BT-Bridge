// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** "שמורים": תמונות וסרטונים ששמרו מהצ'אט. נפתחים בלי חיבור למחשב. */
public final class SavedActivity extends Activity {
    private final List<Saved.Item> items = new ArrayList<>();
    private TextView sub;
    private GridView grid;
    private LinearLayout empty;
    private BaseAdapter adapter;
    private boolean createdDark;
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Th.load(this);
        createdDark = Th.dark;
        Th.window(this);
        LinearLayout root = Th.col(this);
        root.setBackgroundColor(Th.BG);

        LinearLayout bar = Th.row(this);
        bar.setPadding(Th.dp(this, 4), Th.dp(this, 4), Th.dp(this, 4), Th.dp(this, 4));
        bar.setMinimumHeight(Th.dp(this, 64));
        bar.addView(Th.iconButton(this, Glyph.BACK, Th.TEXT, v -> finish()));
        LinearLayout tcol = Th.col(this);
        tcol.setPadding(Th.dp(this, 8), 0, Th.dp(this, 8), 0);
        tcol.addView(Th.text(this, "שמורים", 22, Th.TEXT, false));
        sub = Th.text(this, "", 13, Th.SUB, false);
        tcol.addView(sub);
        bar.addView(tcol, Th.lp(0, -2, 1));
        root.addView(bar);

        grid = new GridView(this);
        grid.setNumColumns(3);
        int gap = Th.dp(this, 3);
        grid.setHorizontalSpacing(gap);
        grid.setVerticalSpacing(gap);
        grid.setPadding(gap, gap, gap, gap);
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        Th.rtl(grid);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> open(items.get(pos)));
        grid.setOnItemLongClickListener((p, v, pos, id) -> { menu(items.get(pos)); return true; });
        root.addView(grid, Th.lp(-1, 0, 1));

        empty = Th.col(this);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(Th.dp(this, 36), 0, Th.dp(this, 36), Th.dp(this, 60));
        Glyph g = new Glyph(this, Glyph.SAVE, Th.HINT);
        empty.addView(g, Th.lp(Th.dp(this, 56), Th.dp(this, 56)));
        TextView et = Th.center(Th.text(this, "עוד אין כאן כלום", 18, Th.TEXT, false));
        et.setPadding(0, Th.dp(this, 16), 0, Th.dp(this, 8));
        empty.addView(et, Th.lp(-1, -2));
        TextView eh = Th.center(Th.text(this, "כדי לשמור תמונה או סרטון מהצ'אט: לחיצה ארוכה על ההודעה ← \"שמירה\".\nמה שנשמר כאן נפתח גם בלי חיבור למחשב.", 14, Th.SUB, false));
        eh.setLineSpacing(0, 1.2f);
        empty.addView(eh, Th.lp(-1, -2));
        root.addView(empty, Th.lp(-1, 0, 1));

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Th.load(this);
        if (Th.dark != createdDark) { recreate(); return; }
        reload();
    }

    private void reload() {
        items.clear();
        items.addAll(Saved.list(this));
        int n = items.size();
        sub.setText(n == 0 ? "תמונות וסרטונים לצפייה בלי חיבור" : (n == 1 ? "פריט אחד" : n + " פריטים") + " · " + Fmt.size(Saved.totalSize(this)));
        grid.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        empty.setVisibility(n > 0 ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }

    private void open(Saved.Item it) {
        if (it.v) { VideoActivity.openSaved(this, it); return; }
        Viewer.image(this, Saved.file(this, it), new Viewer.Action(Glyph.DELETE, "מחיקה", 0xFFFFFFFF, () -> confirmDelete(it)));
    }

    private void menu(Saved.Item it) {
        Sheet s = Sheet.create(this, it.s + (it.n.length() > 0 ? " · " + it.n : ""));
        s.text((it.v ? "סרטון" : "תמונה") + " · " + Fmt.size(Saved.file(this, it).length()) + (it.t > 0 ? " · נשלח " + Fmt.listTime(it.t) : ""));
        s.item(it.v ? Glyph.PLAY : Glyph.IMAGE, it.v ? "צפייה" : "פתיחה", () -> open(it));
        s.item(Glyph.DELETE, "מחיקה", Th.RED, false, () -> confirmDelete(it));
        s.show();
    }

    private void confirmDelete(Saved.Item it) {
        Sheet s = Sheet.create(this, "למחוק מה\"שמורים\"?");
        s.text((it.v ? "הסרטון" : "התמונה") + " יימחק מהטלפון. ההודעה בגוגל צ'אט לא משתנה.");
        s.item(Glyph.DELETE, "מחיקה", Th.RED, false, () -> {
            Saved.remove(this, it);
            Toast.makeText(this, "נמחק", Toast.LENGTH_SHORT).show();
            reload();
        });
        s.item(-1, "ביטול", null);
        s.show();
    }

    private Bitmap thumb(Saved.Item it, int size) {
        String key = it.f;
        Bitmap b = thumbs.get(key);
        if (b != null) return b;
        File f = it.v ? Saved.thumb(this, it) : Saved.file(this, it);
        if (f == null || !f.exists()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int sample = 1;
        while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= size) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        b = BitmapFactory.decodeFile(f.getPath(), o2);
        if (b != null) thumbs.put(key, b);
        return b;
    }

    private final class Adapter extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Object getItem(int p) { return items.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int pos, View cv, ViewGroup parent) {
            int w = (grid.getWidth() > 0 ? grid.getWidth() : getResources().getDisplayMetrics().widthPixels) / 3;
            FrameLayout cell = cv instanceof FrameLayout ? (FrameLayout) cv : null;
            ImageView iv;
            Glyph play;
            if (cell == null) {
                cell = new FrameLayout(SavedActivity.this);
                iv = new ImageView(SavedActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Th.SURFACE2);
                cell.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                FrameLayout pb = new FrameLayout(SavedActivity.this);
                pb.setBackgroundDrawable(Th.round(0x88000000, Th.dp(SavedActivity.this, 20)));
                play = new Glyph(SavedActivity.this, Glyph.PLAY, 0xFFFFFFFF);
                pb.addView(play, new FrameLayout.LayoutParams(Th.dp(SavedActivity.this, 22), Th.dp(SavedActivity.this, 22), Gravity.CENTER));
                cell.addView(pb, new FrameLayout.LayoutParams(Th.dp(SavedActivity.this, 40), Th.dp(SavedActivity.this, 40), Gravity.CENTER));
                cell.setTag(new Object[]{iv, pb});
            }
            Object[] tag = (Object[]) cell.getTag();
            iv = (ImageView) tag[0];
            View pb = (View) tag[1];
            cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, w));
            Saved.Item it = items.get(pos);
            Bitmap b = thumb(it, w);
            iv.setImageBitmap(b);
            pb.setVisibility(it.v ? View.VISIBLE : View.GONE);
            return cell;
        }
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(R.anim.stay, R.anim.out_left);
    }
}
