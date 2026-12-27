package com.btbridge.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.btbridge.app.core.Log
import com.btbridge.app.core.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The widget of the home screen: what is connected, and buttons that open the app at one thing ([QuickActivity]).
 * Drawn only when a connection comes or goes, so it takes nothing from the battery.
 */
class BridgeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ids.forEach { draw(context, manager, it) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = draw(context, manager, id)

    companion object {
        /** Lower than this (dp) only the buttons fit. */
        private const val WITH_STATUS = 84

        /** The first one comes at once: after the app was closed in the middle of a connection, the widget still says "connected". */
        fun start(ctx: Context) {
            CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                App.bridge.sessions.map { status(it) }.distinctUntilChanged().collect { drawAll(ctx) }
            }
        }

        private fun status(list: List<Session>) =
            if (list.isEmpty()) "לא מחובר" else "מחובר · " + list.joinToString(", ") { App.bridge.displayName(it) }

        private fun drawAll(ctx: Context) {
            runCatching {
                // Null on a device without widgets.
                val manager = AppWidgetManager.getInstance(ctx) ?: return
                manager.getAppWidgetIds(ComponentName(ctx, BridgeWidget::class.java)).forEach { draw(ctx, manager, it) }
            }.onFailure { Log.w("widget: $it") }
        }

        private fun draw(ctx: Context, manager: AppWidgetManager, id: Int) {
            val sessions = App.bridge.sessions.value
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            v.setTextViewText(R.id.widget_status, status(sessions))
            v.setImageViewResource(R.id.widget_dot, if (sessions.isEmpty()) R.drawable.widget_dot_off else R.drawable.widget_dot_on)
            // Held upright, the height is the larger of the two. 0: the launcher didn't say.
            val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            v.setViewVisibility(R.id.widget_top, if (height in 1 until WITH_STATUS) View.GONE else View.VISIBLE)
            v.setOnClickPendingIntent(R.id.widget_top, open(ctx, Intent(ctx, MainActivity::class.java)))
            for ((button, what) in listOf(R.id.widget_files to QuickWhat.FILES, R.id.widget_browse to QuickWhat.BROWSE,
                R.id.widget_apps to QuickWhat.APPS, R.id.widget_screen to QuickWhat.SCREEN))
                v.setOnClickPendingIntent(button, open(ctx, Quick.intent(ctx, what)))
            v.setOnClickPendingIntent(R.id.widget_clip, open(ctx, Intent(ctx, ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
            manager.updateAppWidget(id, v)
        }

        /** Each of them has another action or another screen, so Android keeps them apart. */
        private fun open(ctx: Context, intent: Intent): PendingIntent =
            PendingIntent.getActivity(ctx, 30, intent, PI_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
