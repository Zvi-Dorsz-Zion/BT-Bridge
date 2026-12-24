package com.btbridge.chat;

import android.app.Activity;
import android.widget.Toast;

import com.btbridge.chat.Model.Chat;

/** הפעולות על צ'אט שלם: בלחיצה ארוכה ברשימה, ובתפריט שבתוך הצ'אט. */
final class ChatActions {
    private ChatActions() { }

    /**
     * @param changed אחרי נעיצה, השתקה או סימון כנקרא
     * @param gone הצ'אט הוסתר או סומן כלא נקרא: מי שנמצא בתוכו צריך לצאת
     */
    static void add(Sheet s, Activity a, Chat c, Runnable changed, Runnable gone) {
        String gid = c.gid;
        if (c.hasUnread() || c.blocked) s.item(Glyph.DONE_ALL, "סימון כנקרא", () -> {
            ReplyReceiver.markRead(a, gid, true);
            Notifier.cancel(a, gid);
            changed.run();
        });
        else s.item(Glyph.UNREAD, "סימון כלא נקרא", () -> { ReplyReceiver.markUnread(a, gid, null); gone.run(); });
        boolean pinned = Prefs.pinned(a, c), muted = Prefs.muted(a, gid);
        s.item(Glyph.PIN, pinned ? "ביטול הנעיצה" : "נעיצה בראש הרשימה", () -> { Prefs.setPinned(a, gid, !pinned); changed.run(); });
        s.item(muted ? Glyph.BELL : Glyph.BELL_OFF, muted ? "ביטול ההשתקה" : "השתקת ההתראות", () -> {
            Prefs.setMuted(a, gid, !muted);
            if (!muted) Notifier.cancel(a, gid);
            changed.run();
            Toast.makeText(a, muted ? "ההתראות מהצ'אט הזה פעילות" : "ההתראות מהצ'אט הזה הושתקו", Toast.LENGTH_SHORT).show();
        });
        s.item(Glyph.HIDE, "הסתרת הצ'אט", () -> hide(a, c, gone));
    }

    private static void hide(Activity a, Chat c, Runnable gone) {
        Sheet s = Sheet.create(a, "להסתיר את הצ'אט?");
        s.text("הוא יורד מהרשימה בכל המכשירים שלך. שום הודעה לא נמחקת, והוא חוזר כשמגיעה בו הודעה חדשה.");
        s.item(Glyph.HIDE, "הסתרה", () -> {
            String err = ChatLink.ask("hide", c.gid, o -> {
                if (!o.optBoolean("ok")) { toast(a, "ההסתרה נכשלה: " + o.optString("err")); return; }
                Notifier.cancel(a, c.gid);
                toast(a, "הצ'אט הוסתר");
                if (!a.isFinishing()) gone.run();
            });
            if (err != null) toast(a, err);
        });
        s.item(-1, "ביטול", null);
        s.show();
    }

    static void toast(Activity a, String s) { Toast.makeText(a.getApplicationContext(), s, Toast.LENGTH_LONG).show(); }
}
