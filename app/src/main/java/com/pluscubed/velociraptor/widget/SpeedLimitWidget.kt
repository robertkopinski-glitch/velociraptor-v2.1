package com.pluscubed.velociraptor.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews
import com.pluscubed.velociraptor.R
import com.pluscubed.velociraptor.settings.SettingsActivity

/**
 * Standard Android home-screen widget. It displays the same result as the offline
 * foreground service; it never runs a second GPS listener or queries the database.
 */
class SpeedLimitWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids, lastText)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        render(context, manager, intArrayOf(appWidgetId), lastText)
    }

    companion object {
        const val AGAMA_PACKAGE = "altergames.carlauncher"

        @Volatile
        private var lastText = "--"
        private var lastIds = IntArray(0)

        private fun ids(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, SpeedLimitWidget::class.java))

        @JvmStatic
        fun hasWidgets(context: Context): Boolean {
            return try {
                val manager = AppWidgetManager.getInstance(context) ?: return false
                ids(context, manager).isNotEmpty()
            } catch (e: RuntimeException) {
                Log.w("VeloWidget", "Widget host unavailable", e)
                false
            }
        }

        @Synchronized
        fun publish(context: Context, text: String) {
            val changed = lastText != text
            lastText = text
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val widgetIds = ids(context, manager)
                if (!changed && lastIds.contentEquals(widgetIds)) return
                render(context, manager, widgetIds, text)
                lastIds = widgetIds
            } catch (e: RuntimeException) {
                lastIds = IntArray(0)
                Log.w("VeloWidget", "Widget update failed", e)
            }
        }

        private fun render(
            context: Context, manager: AppWidgetManager, widgetIds: IntArray, text: String
        ) {
            if (widgetIds.isEmpty()) return
            val remoteViews = RemoteViews(context.packageName, R.layout.widget_speed_limit)
            remoteViews.setTextViewText(R.id.widget_limit_text, text)
            val openSettings = PendingIntent.getActivity(
                context, 9210,
                Intent(context, SettingsActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            remoteViews.setOnClickPendingIntent(R.id.widget_speed_limit_root, openSettings)
            manager.updateAppWidget(widgetIds, remoteViews)
        }
    }
}
