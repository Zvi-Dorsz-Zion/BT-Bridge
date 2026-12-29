package com.btbridge.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import com.btbridge.app.core.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    companion object {
        lateinit var bridge: Bridge
            private set
        /** False for a moment when Android starts the app for its content provider, which comes before the app itself. */
        val ready: Boolean get() = ::bridge.isInitialized
        const val CHANNEL_SERVICE = "service"
        // One channel for each kind of message, so each can be turned off by itself in Android's settings.
        /** Connections. The name of the only channel there was before 0.15: who turned that one off keeps it off. */
        const val CHANNEL_EVENTS = "events"
        const val CHANNEL_CONTROL = "control"
        const val CHANNEL_FILES = "files"
        const val CHANNEL_UPDATES = "updates"
        const val CHANNEL_TIPS = "tips"
        /** What waits for the user: approving screen sharing, stopping the ring. */
        const val CHANNEL_ASK = "ask"
    }

    /** The first thing that runs. All of it is for Android 4.4. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        com.btbridge.old.OldClasses.add(base)
        com.btbridge.app.core.RecordCodec.plainNonce = Build.VERSION.SDK_INT < 21
    }

    override fun onCreate() {
        super.onCreate()
        val logFile = File(filesDir, "log.txt")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        Log.sink = { msg ->
            android.util.Log.i("BtBridge", msg)
            synchronized(logFile) {
                if (logFile.length() > 1_000_000) logFile.renameTo(File(filesDir, "log.old.txt"))
                logFile.appendText("${fmt.format(Date())} $msg\n")
            }
        }
        Log.tail = { max ->
            synchronized(logFile) {
                runCatching {
                    java.io.RandomAccessFile(logFile, "r").use { f ->
                        val start = maxOf(0L, f.length() - max)
                        f.seek(start)
                        val b = ByteArray((f.length() - start).toInt())
                        f.readFully(b)
                        String(b, Charsets.UTF_8)
                    }
                }.getOrElse { "היומן לא נקרא: ${it.message}" }
            }
        }
        logCrashes()
        com.btbridge.app.core.AppInfo.version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0"
        // Notification channels exist from Android 8.0; before it the notifications simply have no channel.
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_SERVICE, "פועל ברקע", NotificationManager.IMPORTANCE_LOW))
            for ((id, name) in listOf(CHANNEL_EVENTS to "חיבורים", CHANNEL_CONTROL to "צפייה במסך הטלפון ושליטה בו", CHANNEL_FILES to "קבצים שהתקבלו",
                CHANNEL_UPDATES to "עדכונים", CHANNEL_TIPS to "טיפים והסברים", CHANNEL_ASK to "בקשות אישור וצלצול (כדאי להשאיר)"))
                nm.createNotificationChannel(NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT))
        }
        bridge = Bridge(this)
        // Just installed, and not an update: everything is new, and nothing changed.
        runCatching {
            val p = packageManager.getPackageInfo(packageName, 0)
            if (p.firstInstallTime == p.lastUpdateTime) bridge.store.newsSeen = com.btbridge.app.core.AppInfo.version
        }
        AppLinks.start(this)
        KeptTabs.start()
        BridgeWidget.start(this)
    }

    /** From Android 14 only the last of these is still told. When the app only leaves the screen (UI_HIDDEN) nothing has to close. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND) KeptTabs.sleep()
    }

    /**
     * A crash is written to the log, which the computer can show, and then goes on to Android as always. Only where it happened: what an
     * error says may hold an address or something that was written. Errors of the app's own build (LinkageError) hold only names of code.
     * The names are the shortened ones of R8, and mapping.txt of the same version translates them.
     */
    private fun logCrashes() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = StringBuilder("קריסה, גרסה ${com.btbridge.app.core.AppInfo.version}, אנדרואיד ${Build.VERSION.RELEASE}, ${thread.name}")
                var e: Throwable? = error
                var depth = 0
                while (e != null && depth < 4) {
                    text.append("\n  ").append(e.javaClass.name)
                    if (e is LinkageError) text.append(": ").append(e.message)
                    e.stackTrace.take(20).forEach { text.append("\n    ").append(it) }
                    e = e.cause
                    depth++
                }
                Log.w(text.toString())
            }
            next?.uncaughtException(thread, error)
        }
    }
}

/** A system service; works on every Android version (getSystemService(Class) exists only from 6.0). */
inline fun <reified T : Any> Context.service(): T? = ContextCompat.getSystemService(this, T::class.java)

/** PendingIntent.FLAG_IMMUTABLE exists from Android 6.0; before it every PendingIntent is like that anyway. */
val PI_IMMUTABLE: Int = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

/** A notification on [channel]; Android 7.1 and older have no channels. */
fun notificationBuilder(ctx: Context, channel: String): Notification.Builder =
    if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel)
    else Notification.Builder(ctx)

/** The same button in every version: Android 4.4 has no [Notification.Action.Builder]. */
@Suppress("DEPRECATION")
fun Notification.Builder.button(title: String, intent: PendingIntent): Notification.Builder =
    if (OldAndroid.here) addAction(0, title, intent) else addAction(notificationAction(title, intent))

/** A text-only button on a notification. */
private fun notificationAction(title: String, intent: PendingIntent): Notification.Action =
    if (Build.VERSION.SDK_INT >= 23) Notification.Action.Builder(null as android.graphics.drawable.Icon?, title, intent).build()
    else Notification.Action.Builder(0, title, intent).build()
