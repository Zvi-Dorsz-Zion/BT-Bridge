package com.btbridge.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.btbridge.app.core.Log

/**
 * "Ring the phone" from the computer: the alarm sound at full alarm volume, with vibration, for 30 seconds
 * or until stopped from the notification or by opening the app.
 */
object Ring {
    private const val NOTIF_ID = 9
    private const val STOP = "com.btbridge.app.RING_STOP"
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var oldVolume = -1
    private var token = 0

    fun start(ctx: Context, from: String) {
        val app = ctx.applicationContext
        main.post { runCatching { startHere(app, from) }.onFailure { Log.w("ring: ${it.message}") } }
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        main.post { stopHere(app) }
    }

    private fun startHere(ctx: Context, from: String) {
        stopHere(ctx)
        val am = ctx.service<AudioManager>()
        runCatching {
            if (am != null) {
                oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            }
        }
        val uri = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        // Kept in [player] before anything can fail, so stopHere releases it and always puts the alarm volume back.
        val mp = MediaPlayer()
        player = mp
        try {
            @Suppress("DEPRECATION")
            if (OldAndroid.here) mp.setAudioStreamType(AudioManager.STREAM_ALARM)
            else mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.setDataSource(ctx, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
        } catch (e: Exception) {
            stopHere(ctx)
            throw e
        }
        @Suppress("DEPRECATION")
        runCatching {
            val v = ctx.service<Vibrator>()
            if (Build.VERSION.SDK_INT >= 26) v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
            else v?.vibrate(longArrayOf(0, 600, 400), 0)
        }
        val stopIntent = PendingIntent.getBroadcast(ctx, 9, Intent(ctx, RingStopReceiver::class.java).setAction(STOP),
            PI_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = notificationBuilder(ctx, App.CHANNEL_ASK)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("$from מצלצל לטלפון")
            .setContentText("הקש כדי להפסיק")
            .setContentIntent(stopIntent)
            .setDeleteIntent(stopIntent)
            .button("הפסק", stopIntent)
            .setAutoCancel(true)
            .build()
        runCatching { ctx.service<NotificationManager>()?.notify(NOTIF_ID, n) }
        val mine = ++token
        main.postDelayed({ if (token == mine) stopHere(ctx) }, 30_000)
    }

    private fun stopHere(ctx: Context) {
        val p = player
        player = null
        if (p != null) {
            runCatching { p.stop() }
            runCatching { p.release() }
            runCatching { ctx.service<Vibrator>()?.cancel() }
        }
        // Even when the sound never started (it couldn't be loaded): the alarm volume goes back to what it was.
        if (oldVolume >= 0) runCatching {
            ctx.service<AudioManager>()?.setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0)
        }
        oldVolume = -1
        if (p != null) runCatching { ctx.service<NotificationManager>()?.cancel(NOTIF_ID) }
    }
}

class RingStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Ring.stop(context)
}

/**
 * Sends the phone's notifications to the computer (PROTOCOL.md section 5, "notif").
 * The user allows it once: Settings → Notification access → גשר בלוטוס.
 */
class BridgeNotifications : NotificationListenerService() {
    /** The last text sent per notification, so an update that changes nothing isn't sent again. */
    private val recent = com.btbridge.app.core.Newest<String, String>(200)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName == packageName || sbn.isOngoing) return
            val n = sbn.notification
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val ex = n.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) return
            val sig = "$title\n$text"
            synchronized(recent) {
                if (recent[keyOf(sbn)] == sig) return
                recent[keyOf(sbn)] = sig
            }
            val app = runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrDefault(sbn.packageName)
            val canReply = replyAction(n) != null
            App.bridge.runInBackground { App.bridge.forwardNotification(app, title, text, keyOf(sbn), canReply) }
        } catch (e: Exception) {
            Log.w("notification: ${e.message}")
        }
    }

    /** Android 4.4 doesn't tell that it is connected; it binds, and that is all. */
    override fun onBind(intent: Intent?): android.os.IBinder? = super.onBind(intent).also { if (OldAndroid.here) instance = this }
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    companion object {
        @Volatile private var instance: BridgeNotifications? = null

        fun isEnabled(ctx: Context) = ctx.packageName in NotificationManagerCompat.getEnabledListenerPackages(ctx)

        private fun keyOf(n: StatusBarNotification): String = if (OldAndroid.here) OldAndroid.key(n) else n.key

        /** The "reply" button of a notification (a messaging app's), if it has one. There are none before Android 5.0. */
        private fun replyAction(n: Notification): Notification.Action? =
            if (OldAndroid.here) null else n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }

        private fun find(key: String): StatusBarNotification {
            val svc = instance ?: throw com.btbridge.app.core.RemoteException("denied", "אין לגשר בלוטוס גישה להתראות בטלפון")
            return svc.activeNotifications?.firstOrNull { keyOf(it) == key }
                ?: throw com.btbridge.app.core.RemoteException("notfound", "ההתראה כבר לא קיימת בטלפון")
        }

        /** Answers a notification from the computer, the same as typing in its "reply" box on the phone. */
        fun reply(ctx: Context, key: String, text: String) {
            val action = replyAction(find(key).notification)
                ?: throw com.btbridge.app.core.RemoteException("unsupported", "אי אפשר לענות על ההתראה הזו")
            val results = android.os.Bundle()
            for (ri in action.remoteInputs) if (ri.allowFreeFormInput) results.putCharSequence(ri.resultKey, text)
            val intent = Intent()
            android.app.RemoteInput.addResultsToIntent(action.remoteInputs, intent, results)
            action.actionIntent.send(ctx, 0, intent)
        }

        /** Opens what the notification leads to (the chat, the email) on the phone. */
        fun open(key: String) {
            val n = find(key).notification
            (n.contentIntent ?: throw com.btbridge.app.core.RemoteException("unsupported", "ההתראה הזו לא נפתחת")).send()
        }

        fun dismiss(key: String) {
            val n = find(key)
            @Suppress("DEPRECATION")
            if (OldAndroid.here) instance?.cancelNotification(n.packageName, n.tag, n.id)
            else instance?.cancelNotification(key)
        }
    }
}

/** The phone's apps, for the computer: the list, and opening one (PROTOCOL.md section 4, "apps" and "launch"). */
object PhoneApps {
    fun list(ctx: Context): org.json.JSONArray {
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val arr = org.json.JSONArray()
        pm.queryIntentActivities(main, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .filter { it.second != ctx.packageName }
            .sortedBy { it.first.lowercase() }
            .forEach { (label, pkg) -> arr.put(org.json.JSONObject().put("label", label).put("pkg", pkg)) }
        return arr
    }

    /**
     * Opens an app. Android lets a background app open screens only in some cases; "control from the computer"
     * (the accessibility service) is one of them, so it is asked for when it is off.
     */
    fun launch(ctx: Context, pkg: String) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw com.btbridge.app.core.RemoteException("notfound", "האפליקציה לא נמצאה בטלפון")
        // Android 4.4 lets every app do it.
        if (!OldAndroid.here && !BridgeAccessibility.isEnabled(ctx))
            throw com.btbridge.app.core.RemoteException("denied", "כדי לפתוח אפליקציות מהמחשב, הפעל בטלפון: הגדרות ← נגישות ← גשר בלוטוס")
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Sends the phone's clipboard to the computer. Android lets only the app on screen read the clipboard. */
object ClipSend {
    /** Returns a message for the user. */
    fun send(text: String?): String {
        val b = App.bridge
        return when {
            text.isNullOrEmpty() -> "הלוח ריק"
            !b.store.shareClipboard -> "הלוח המשותף כבוי בהגדרות"
            b.sessions.value.none { it.has("clip") } -> "אין מחשב מחובר"
            b.shareClipboard(text, force = true) -> "הלוח נשלח למחשב"
            else -> "הלוח לא נשלח"
        }
    }

    fun current(ctx: Context): String? = runCatching {
        ctx.service<ClipboardManager>()?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(ctx)?.toString()
    }.getOrNull()
}

/**
 * "Send clipboard to computer" from the notification: an invisible screen that reads the clipboard
 * the moment it has focus (Android 10+ allows that only then), sends it, and closes.
 */
class ClipSendActivity : Activity() {
    private var done = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        Toast.makeText(this, ClipSend.send(ClipSend.current(this)), Toast.LENGTH_SHORT).show()
        finish()
    }
}
