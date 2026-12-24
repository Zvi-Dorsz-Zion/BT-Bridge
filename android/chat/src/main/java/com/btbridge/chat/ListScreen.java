package com.btbridge.chat;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** הבסיס של מסכי הרשימות: סרגל עליון עם חזרה, חיפוש או כותרת, ורשימה של תמונה, שם, שעה ושורה. */
abstract class ListScreen extends Activity {
    static final class Line {
        String name = "", time = "", avatar = "", emoji = "";
        CharSequence text = "";
        boolean group;
        Runnable open;
    }

    protected final List<Line> lines = new ArrayList<>();
    protected EditText search;
    private TextView empty;
    private ListView list;
    private boolean createdDark;
    private final Adapter adapter = new Adapter();

    /** רמז לשדה החיפוש, או null כשאין חיפוש ויש כותרת. */
    protected abstract String hint();
    protected abstract String title();
    protected abstract String emptyText();
    /** ממלא את lines. */
    protected abstract void fill(String query);

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Th.load(this);
        createdDark = Th.dark;
        Th.window(this);
        LinearLayout root = Th.col(this);
        root.setBackgroundColor(Th.BG);
        LinearLayout bar = Th.row(this);
        bar.setPadding(Th.dp(this, 4), Th.dp(this, 4), Th.dp(this, 12), Th.dp(this, 4));
        bar.setMinimumHeight(Th.dp(this, 64));
        bar.addView(Th.iconButton(this, Glyph.BACK, Th.TEXT, v -> finish()));
        LinearLayout col = Th.col(this);
        col.setPadding(Th.dp(this, 8), 0, Th.dp(this, 8), 0);
        TextView t = Th.text(this, title(), hint() == null ? 20 : 13, hint() == null ? Th.TEXT : Th.SUB, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        if (hint() != null) {
            search = new EditText(this);
            search.setHint(hint());
            search.setHintTextColor(Th.HINT);
            search.setTextColor(Th.TEXT);
            search.setTextSize(17);
            search.setSingleLine(true);
            search.setInputType(InputType.TYPE_CLASS_TEXT);
            search.setBackgroundDrawable(null);
            search.setPadding(0, Th.dp(this, 2), 0, Th.dp(this, 4));
            search.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            col.addView(search, Th.lp(-1, -2));
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
                public void onTextChanged(CharSequence s, int a, int b2, int c) { }
                public void afterTextChanged(Editable s) { list.removeCallbacks(later); list.postDelayed(later, 200); }
            });
        }
        bar.addView(col, Th.lp(0, -2, 1));
        root.addView(bar);
        View line = new View(this);
        line.setBackgroundColor(Th.LINE);
        root.addView(line, Th.lp(-1, 1));
        list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(adapter);
        list.setCacheColorHint(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setOnItemClickListener((p, v, pos, id) -> lines.get(pos).open.run());
        root.addView(list, Th.lp(-1, 0, 1));
        empty = Th.center(Th.text(this, "", 15, Th.SUB, false));
        empty.setLineSpacing(0, 1.2f);
        empty.setPadding(Th.dp(this, 32), Th.dp(this, 48), Th.dp(this, 32), 0);
        root.addView(empty, Th.lp(-1, 0, 1));
        setContentView(root);
    }

    private final Runnable later = this::reload;

    protected final void reload() {
        lines.clear();
        fill(search == null ? "" : search.getText().toString().trim());
        adapter.notifyDataSetChanged();
        list.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
        empty.setVisibility(lines.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(emptyText());
    }

    @Override
    protected void onResume() {
        super.onResume();
        Th.load(this);
        if (Th.dark != createdDark) { recreate(); return; }
        reload();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(R.anim.stay, R.anim.out_left);
    }

    private final class Adapter extends BaseAdapter {
        public int getCount() { return lines.size(); }
        public Object getItem(int p) { return lines.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int pos, View v, ViewGroup parent) {
            ListScreen a = ListScreen.this;
            Object[] h;
            if (v == null) {
                LinearLayout row = Th.row(a);
                row.setPadding(Th.dp(a, 16), Th.dp(a, 10), Th.dp(a, 16), Th.dp(a, 10));
                row.setMinimumHeight(Th.dp(a, 60));
                row.setBackgroundDrawable(Th.ripple(0));
                AvatarView av = new AvatarView(a);
                row.addView(av, Th.lp(Th.dp(a, 40), Th.dp(a, 40)));
                LinearLayout col = Th.col(a);
                col.setPadding(Th.dp(a, 14), 0, Th.dp(a, 14), 0);
                LinearLayout top = Th.row(a);
                TextView name = Th.text(a, "", 15.5f, Th.TEXT, false), time = Th.text(a, "", 12.5f, Th.SUB, false), text = Th.text(a, "", 14, Th.SUB, false);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                time.setPadding(Th.dp(a, 8), 0, Th.dp(a, 8), 0);
                Th.autoDir(text);   // כתובת מייל נקראת משמאל לימין
                top.addView(name, Th.lp(0, -2, 1));
                top.addView(time);
                col.addView(top);
                col.addView(text, Th.lp(-1, -2));
                row.addView(col, Th.lp(0, -2, 1));
                h = new Object[]{av, name, time, text};
                row.setTag(h);
                v = row;
            } else h = (Object[]) v.getTag();
            Line l = lines.get(pos);
            ((AvatarView) h[0]).set(l.name, l.avatar, l.group, l.emoji);
            ((TextView) h[1]).setText(l.name);
            ((TextView) h[2]).setText(l.time);
            ((TextView) h[3]).setText(l.text);
            ((TextView) h[3]).setVisibility(l.text.length() > 0 ? View.VISIBLE : View.GONE);
            return v;
        }
    }
}
