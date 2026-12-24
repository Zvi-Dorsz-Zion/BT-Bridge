// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.util.List;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;

/** הפעולות שבהתראה: תשובה, סימון כנקרא, וסגירה. */
public final class ReplyReceiver extends BroadcastReceiver {
    static final String REPLY = "com.btbridge.chat.REPLY", READ = "com.btbridge.chat.READ", DISMISS = "com.btbridge.chat.DISMISS";

    @Override
    public void onReceive(Context c, Intent i) {
        String gid = i.getStringExtra("g");
        if (gid == null) return;
        String a = i.getAction();
        if (DISMISS.equals(a)) { Notifier.forget(gid); return; }
        if (READ.equals(a)) {
            markRead(c, gid);
            Notifier.cancel(c, gid);
            return;
        }
        if (REPLY.equals(a) && Build.VERSION.SDK_INT >= 20) {
            Bundle r = RemoteInput.getResultsFromIntent(i);
            CharSequence text = r == null ? null : r.getCharSequence(Notifier.KEY_REPLY);
            if (text == null || text.toString().trim().length() == 0) return;
            reply(c, gid, text.toString().trim());
        }
    }

    /** תשובה מתוך ההתראה, בטלפון או במחשב. */
    static void reply(Context c, String gid, String text) {
        if (!ChatLink.ready(c, gid)) Toast.makeText(c, Prefs.autoSend(c) ? "אין חיבור למחשב. ההודעה תישלח לבד כשהוא יתחבר" : "אין חיבור למחשב. ההודעה מחכה בצ'אט, ולא תישלח לבד", Toast.LENGTH_LONG).show();
        ChatLink.sendMessage(c, gid, text, null);
        markRead(c, gid);
        Notifier.replied(c, gid);
    }

    static void markRead(Context c, String gid) { markRead(c, gid, false); }

    /** @param asked המשתמש ביקש במפורש, ולכן הסימון עובר גם לגוגל צ'אט כשהסימון האוטומטי לא עובר. */
    static void markRead(Context c, String gid, boolean asked) {
        Store st = Store.get(c);
        Chat ch = st.chat(gid);
        if (ch == null) return;
        long t = ch.sort;
        List<Msg> l = st.snapshot(gid);
        for (Msg m : l) if (m.state == Msg.OK && m.time > t) t = m.time;
        st.markReadLocal(gid, t);
        if (asked || Prefs.syncRead(c)) ChatLink.read(gid, t);
    }

    /** לא נקרא מההודעה הזו והלאה. בלי הודעה: מההודעה האחרונה שכתב מישהו אחר. */
    static void markUnread(Context c, String gid, Msg from) {
        Store st = Store.get(c);
        Chat ch = st.chat(gid);
        if (ch == null) return;
        long t = from != null ? from.time : 0;
        if (from == null) {
            long any = ch.sort;
            for (Msg m : st.snapshot(gid)) if (m.state == Msg.OK && !m.in && !m.sys && !m.del) {
                any = Math.max(any, m.time);
                if (!m.me && m.time > t) t = m.time;
            }
            if (t == 0) t = any;
        }
        st.markUnreadLocal(gid, t);
        ChatLink.unread(gid, t);
    }
}
