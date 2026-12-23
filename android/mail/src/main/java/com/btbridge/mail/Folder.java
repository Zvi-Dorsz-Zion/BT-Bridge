package com.btbridge.mail;

import org.json.JSONObject;

import java.util.List;

/** תיבה בתפריט הצד: מה מבקשים מהמחשב, ואילו שיחות שייכות אליה לפי התוויות שלהן. */
final class Folder {
    /** מה שנשלח למחשב: "@inbox" וכדומה, או חיפוש. */
    final String q;
    final String title;
    final int icon;
    /** תווית שמגדירה את התיבה, או ריק כשאי אפשר לדעת לפי התוויות (חיפוש). */
    final String label;

    Folder(String q, String title, int icon, String label) { this.q = q; this.title = title; this.icon = icon; this.label = label; }

    static final String OUTBOX = "@outbox";

    static final Folder PRIMARY = new Folder("@primary", "ראשי", R.drawable.ic_inbox, "personal");
    static final Folder INBOX = new Folder("@inbox", "כל הדואר הנכנס", R.drawable.ic_all_inbox, "^i");
    static final Folder[] TABS = {
            new Folder("@promo", "קידומי מכירות", R.drawable.ic_sell, "promo"),
            new Folder("@social", "רשתות חברתיות", R.drawable.ic_people, "social"),
            new Folder("@updates", "עדכונים", R.drawable.ic_info, "notification"),
            new Folder("@forums", "פורומים", R.drawable.ic_forum, "group"),
    };
    static final Folder[] REST = {
            new Folder("@starred", "מסומן בכוכב", R.drawable.ic_star_border, "^t"),
            new Folder("@important", "חשוב", R.drawable.ic_label_important, ""),
            new Folder("@sent", "נשלח", R.drawable.ic_send, "^f"),
            new Folder(OUTBOX, "דואר יוצא", R.drawable.ic_outbox, ""),
            new Folder("@drafts", "טיוטות", R.drawable.ic_insert_drive_file, "^r"),
            new Folder("@all", "כל הדואר", R.drawable.ic_email, "all"),
            new Folder("@spam", "ספאם", R.drawable.ic_report, "^s"),
            new Folder("@trash", "אשפה", R.drawable.ic_delete, "^k"),
    };

    static Folder label(String id, String name) { return new Folder("@label:" + id, name, R.drawable.ic_label, id); }
    static Folder search(String text) { return new Folder(text, text, R.drawable.ic_search, ""); }

    static Folder of(String q, List<String[]> labels) {
        if (q.equals(PRIMARY.q)) return PRIMARY;
        if (q.equals(INBOX.q)) return INBOX;
        for (Folder f : TABS) if (f.q.equals(q)) return f;
        for (Folder f : REST) if (f.q.equals(q)) return f;
        if (q.startsWith("@label:")) {
            for (String[] l : labels) if (q.equals("@label:" + l[0])) return label(l[0], l[1]);
            return PRIMARY;
        }
        return search(q);
    }

    /** האם יודעים לבד מה שייך לתיבה. */
    boolean knows() { return !label.isEmpty(); }

    boolean has(JSONObject row) {
        boolean trash = Store.has(row, "^k"), spam = Store.has(row, "^s");
        if (label.equals("^k")) return trash;
        if (label.equals("^s")) return spam;
        if (trash || spam) return false;
        switch (label) {
            case "all": return true;
            // בחשבון בלי כרטיסיות הכול מסומן כאישי, ומה שלא מסומן כלל שייך לראשי
            case "personal": return Store.has(row, "^i") && Store.tab(row).isEmpty();
            case "promo": case "social": case "notification": case "group": return Store.has(row, "^i") && Store.tab(row).equals(label);
            default: return Store.has(row, label);
        }
    }

    /** התיבה שממנה "ארכיון" מוציא. */
    boolean inbox() { return label.equals("^i") || label.equals("personal") || this.q.equals("@promo") || this.q.equals("@social") || this.q.equals("@updates") || this.q.equals("@forums"); }
}
