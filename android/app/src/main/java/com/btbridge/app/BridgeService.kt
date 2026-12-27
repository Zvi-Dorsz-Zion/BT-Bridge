package com.btbridge.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps Bluetooth listening and connections alive while the app is in the background. */
class BridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var text = "מוכן לחיבורים"
    /** The transfer shown in the notification now. */
    private var progress: Progress? = null

    /** [percent] is -1 while the size isn't known yet. */
    private data class Progress(val text: String, val percent: Int)

    companion object {
        private const val ID = 1
        private const val OPEN_ID = 10
        @Volatile private var instance: BridgeService? = null

        /** startForegroundService on Android 8.0+, a plain startService before it. */
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, BridgeService::class.java))

        /** Android 10+ needs a "media projection" foreground service before screen capture starts. */
        fun promoteForProjection(ctx: Context) {
            val s = instance ?: return
            // Before Android 10 there are no service types: the service is already in the foreground.
            if (Build.VERSION.SDK_INT < 29) return
            s.startForeground(ID, s.build(s.text),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        var foreground = false
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, build(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(ID, build(text))
            foreground = true
        } catch (e: Exception) {
            // Android 14+ refuses this service type until the Bluetooth permission is granted.
            com.btbridge.app.core.Log.w("startForeground: ${e.message}")
        }
        if (!foreground && Build.VERSION.SDK_INT >= 29) {
            // Try once more without a type.
            try {
                startForeground(ID, build(text))
                foreground = true
            } catch (e: Exception) {
                com.btbridge.app.core.Log.w("startForeground without a type: ${e.message}")
            }
        }
        // Never stay "started but not in the foreground": Android would kill the app for it. The app still works while open.
        if (!foreground) stopSelf()

        val b = App.bridge
        b.start()
        val nm = service<NotificationManager>()!!
        scope.launch {
            b.sessions.collect { list ->
                text = if (list.isEmpty()) "מוכן לחיבורים" else "מחובר ל: " + list.joinToString(", ") { b.displayName(it) }
                nm.notify(ID, build(text))
            }
        }
        scope.launch {
            var shownAt = 0L
            b.tick.collect {
                val going = b.transfers.value.filter { it.running }
                val p = (going.firstOrNull { !it.onComputer } ?: going.firstOrNull())?.let { t ->
                    val pct = if (t.total > 0) (t.percent * 100).toInt() else -1
                    Progress((if (t.upload) "שולח: " else if (t.onComputer) "יורד למחשב: " else "מקבל: ") + t.name + (if (pct >= 0) " · $pct%" else ""), pct)
                }
                val now = android.os.SystemClock.elapsedRealtime()
                // Once a second is enough (Android drops notifications that change too often); the end shows at once.
                if (p == progress || (p != null && now - shownAt < 1000)) return@collect
                progress = p
                shownAt = now
                nm.notify(ID, build(text))
            }
        }
        scope.launch {
            var n = 100
            b.notices.collect { m -> runCatching { nm.notify(m.id ?: n++, event(m.channel, m.text, openApp())) } }
        }
        scope.launch {
            var n = 1000
            b.received.collect { r ->
                val file = r.file
                val open = openFile(file, n)
                val msg = if (r.update) "התקבל עדכון לגשר בלוטוס מ-${r.from}. הקש כדי להתקין." else "התקבל ${file.name} מ-${r.from}"
                runCatching { nm.notify(n++, event(if (r.update) App.CHANNEL_UPDATES else App.CHANNEL_FILES, msg, open)) }
            }
        }
        scope.launch {
            b.newVersions.collect { v ->
                runCatching { nm.notify(NewsReceiver.NOTIFICATION, newVersion(v)) }
                b.store.newsTold = v.key
            }
        }
        scope.launch {
            // Only the last one that was asked for: this one takes the place of the one before.
            b.toOpen.collect { o ->
                runCatching { nm.notify(OPEN_ID, event(App.CHANNEL_ASK, "${o.from} מבקש לפתוח כאן את ${o.file.name}. הקש כדי לפתוח.", openFile(o.file, OPEN_ID))) }
            }
        }
    }

    /** For a notification: opens the file in the app that takes it. */
    private fun openFile(file: java.io.File, code: Int): PendingIntent = runCatching {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        PendingIntent.getActivity(this, code, LocalFiles.viewIntent(this, uri, mime), PI_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }.getOrNull() ?: openApp()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        instance = null
        scope.cancel()
        Projection.stop()
        super.onDestroy()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PI_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** "A newer version is out". The phone is updated from the computer, so this only tells. */
    private fun newVersion(v: Bridge.NewVersion): Notification {
        val short = "יצאה גרסה ${v.version}. מעדכנים קודם את המחשב, ומשם את הטלפון."
        fun answer(what: String, code: Int) = PendingIntent.getBroadcast(this, code,
            Intent(this, NewsReceiver::class.java).setAction(what).putExtra("version", v.version), PI_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return notificationBuilder(this, App.CHANNEL_UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("גשר בלוטוס")
            .setContentText(short)
            .setStyle(Notification.BigTextStyle().bigText((listOf(short) + v.notes.map { "• $it" }).joinToString("\n")))
            .setContentIntent(openApp())
            .addAction(notificationAction("הזכר אחר כך", answer(NewsReceiver.LATER, 20)))
            .addAction(notificationAction("דלג על הגרסה הזו", answer(NewsReceiver.SKIP, 21)))
            .setAutoCancel(true)
            .build()
    }

    private fun event(channel: String, msg: String, intent: PendingIntent): Notification =
        notificationBuilder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("גשר בלוטוס")
            .setContentText(msg)
            .setStyle(Notification.BigTextStyle().bigText(msg))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()

    private fun build(text: String): Notification {
        val clip = PendingIntent.getActivity(this, 5,
            Intent(this, ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PI_IMMUTABLE)
        return notificationBuilder(this, App.CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("גשר בלוטוס")
            .setContentText(progress?.text ?: text)
            .setOngoing(true)
            .apply { progress?.let { setProgress(100, maxOf(0, it.percent), it.percent < 0) } }
            .setContentIntent(openApp())
            .apply { if (App.bridge.store.shareClipboard) addAction(notificationAction("שלח את הלוח למחשב", clip)) }
            .build()
    }
}

/** Starts the background service after the phone boots, so the computer can connect without opening the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            runCatching { BridgeService.start(context) }
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) App.bridge.reconnectLast()
    }
}
