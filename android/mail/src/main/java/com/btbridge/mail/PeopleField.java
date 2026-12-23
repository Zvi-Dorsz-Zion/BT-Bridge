package com.btbridge.mail;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AutoCompleteTextView;
import android.widget.BaseAdapter;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** שדה של נמענים: תגיות, והקלדה עם הצעות. השורות נשברות לפי הרוחב. */
@SuppressLint("ViewConstructor")
final class PeopleField extends ViewGroup {
    private static final Pattern MAIL = Pattern.compile("[^\\s<>\",;]+@[^\\s<>\",;]+\\.[^\\s<>\",;]+");

    private final AutoCompleteTextView input;
    private final List<String[]> people = new ArrayList<>();
    private final Runnable changed;
    private boolean quiet;

    PeopleField(Context c, Runnable changed) {
        super(c);
        this.changed = changed;
        input = new AutoCompleteTextView(c);
        input.setBackground(null);
        input.setTextSize(15);
        input.setTextColor(Ui.TEXT);
        input.setSingleLine(true);
        input.setPaddingRelative(0, Ui.dp(c, 8), 0, Ui.dp(c, 8));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        input.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        input.setTextAlignment(TEXT_ALIGNMENT_VIEW_START);
        input.setThreshold(1);
        input.setDropDownWidth(Math.min(Ui.dp(c, 320), c.getResources().getDisplayMetrics().widthPixels - Ui.dp(c, 16)));
        input.setAdapter(new Suggest());
        input.setOnItemClickListener((p, v, i, id) -> { String[] x = (String[]) p.getItemAtPosition(i); input.setText(""); add(x[0], x[1]); });
        input.setOnFocusChangeListener((v, on) -> { if (!on) take(); });
        input.setOnEditorActionListener((v, a, e) -> { boolean any = input.length() > 0; take(); return any; });
        input.setOnKeyListener((v, k, e) -> {
            if (k != KeyEvent.KEYCODE_DEL || e.getAction() != KeyEvent.ACTION_DOWN || input.length() > 0 || people.isEmpty()) return false;
            people.remove(people.size() - 1);
            draw();
            return true;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int n) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int n) { }
            @Override
            public void afterTextChanged(Editable e) {
                String s = e.toString();
                if (!quiet && (s.endsWith(",") || s.endsWith(";") || s.endsWith(" ") && MAIL.matcher(s.trim()).matches() || s.contains("\n"))) take();
                changed.run();
            }
        });
        addView(input);
        setOnClickListener(v -> focus());
    }

    void focus() { input.requestFocus(); }
    boolean isEmpty() { return people.isEmpty() && input.length() == 0; }

    void add(String mail, String name) {
        mail = mail.trim();
        for (String[] p : people) if (p[0].equalsIgnoreCase(mail)) return;
        if (mail.isEmpty()) return;
        people.add(new String[]{mail, name == null ? "" : name});
        draw();
        changed.run();
    }

    void add(JSONArray l) { for (int i = 0; l != null && i < l.length(); i++) add(l.optJSONArray(i).optString(0), l.optJSONArray(i).optString(1)); }

    /** מה שהוקלד הופך לתגיות. מה שאינו כתובת נשאר בשדה. */
    boolean take() {
        String s = input.getText().toString().trim();
        if (s.isEmpty()) return true;
        Matcher m = MAIL.matcher(s);
        boolean any = false;
        while (m.find()) { add(m.group(), ""); any = true; }
        quiet = true;
        if (any) input.setText("");
        quiet = false;
        return any;
    }

    JSONArray json() {
        JSONArray l = new JSONArray();
        for (String[] p : people) l.put(new JSONArray().put(p[0]).put(p[1]));
        return l;
    }

    private void draw() {
        while (getChildCount() > 1) removeViewAt(0);
        Context c = getContext();
        for (int i = 0; i < people.size(); i++) {
            String[] p = people.get(i);
            LinearLayout l = Ui.row(c);
            l.setBackground(Ui.press(Ui.outline(0, Ui.dp(c, 16), Ui.dark ? 0xFF5F6368 : 0xFFC4C7C5, Ui.dp(c, 1)), Ui.dp(c, 16)));
            l.setPaddingRelative(Ui.dp(c, 4), Ui.dp(c, 3), Ui.dp(c, 10), Ui.dp(c, 3));
            AvatarView a = new AvatarView(c);
            a.set(p[1], p[0], false);
            l.addView(a, Ui.lp(Ui.dp(c, 24), Ui.dp(c, 24)));
            TextView t = Ui.line(Ui.text(c, p[1].isEmpty() ? p[0] : p[1], 13.5f, Ui.TEXT, false));
            l.addView(t, Ui.margins(Ui.lp(Ui.WRAP, Ui.WRAP), Ui.dp(c, 6), 0, 0, 0));
            l.setContentDescription("הסרת " + t.getText());
            l.setOnClickListener(v -> new android.app.AlertDialog.Builder(c).setMessage(p[1].isEmpty() ? p[0] : p[1] + "\n" + p[0]).setPositiveButton("הסרה", (d, w) -> { people.remove(p); draw(); changed.run(); }).setNegativeButton("ביטול", null).show());
            addView(l, i);
        }
        requestLayout();
    }

    // ---------------------------------------------------------------- סידור בשורות, מימין לשמאל

    private int place(int width, boolean really) {
        int gap = Ui.dp(getContext(), 6), x = 0, y = gap / 2, line = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            boolean in = v == input;
            int least = Ui.dp(getContext(), 90);
            if (!in) v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int w = in ? least : v.getMeasuredWidth();
            if (x > 0 && x + w > width) { x = 0; y += line + gap; line = 0; }
            if (in) { w = width - x; v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)); }
            int h = v.getMeasuredHeight();
            if (really) v.layout(width - x - w, y, width - x, y + h);
            x += w + gap;
            line = Math.max(line, h);
        }
        return y + line + gap / 2;
    }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        setMeasuredDimension(w, Math.max(Ui.dp(getContext(), 44), place(w, false)));
    }

    @Override protected void onLayout(boolean ch, int l, int t, int r, int b) { place(r - l, true); }

    // ---------------------------------------------------------------- הצעות

    private final class Suggest extends BaseAdapter implements Filterable {
        private List<String[]> all = new ArrayList<>();
        @Override public int getCount() { return all.size(); }
        @Override public Object getItem(int i) { return all.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View old, ViewGroup g) {
            Context c = getContext();
            LinearLayout l = Ui.row(c), w = Ui.col(c);
            l.setBackgroundColor(Ui.PANEL);
            l.setLayoutDirection(LAYOUT_DIRECTION_RTL);
            l.setPaddingRelative(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8));
            AvatarView a = new AvatarView(c);
            a.set(all.get(i)[1], all.get(i)[0], false);
            l.addView(a, Ui.lp(Ui.dp(c, 34), Ui.dp(c, 34)));
            String n = all.get(i)[1];
            w.addView(Ui.line(Ui.text(c, n.isEmpty() ? all.get(i)[0] : n, 14.5f, Ui.TEXT, false)), Ui.lp(Ui.MATCH, Ui.WRAP));
            if (!n.isEmpty()) w.addView(Ui.line(Ui.text(c, all.get(i)[0], 12.5f, Ui.SUB, false)), Ui.margins(Ui.lp(Ui.MATCH, Ui.WRAP), 0, Ui.dp(c, 2), 0, 0));
            l.addView(w, Ui.margins(Ui.grow(), Ui.dp(c, 12), 0, 0, 0));
            return l;
        }

        @Override
        public Filter getFilter() {
            return new Filter() {
                @Override
                protected FilterResults performFiltering(CharSequence s) {
                    FilterResults r = new FilterResults();
                    List<String[]> l = s == null ? new ArrayList<>() : Store.get(getContext()).suggest(s.toString());
                    r.values = l;
                    r.count = l.size();
                    return r;
                }
                @SuppressWarnings("unchecked")
                @Override
                protected void publishResults(CharSequence s, FilterResults r) { all = r.values == null ? new ArrayList<>() : (List<String[]>) r.values; notifyDataSetChanged(); }
                @Override public CharSequence convertResultToString(Object o) { return ((String[]) o)[0]; }
            };
        }
    }
}
