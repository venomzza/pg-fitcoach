package com.pgfitcoach.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.text.NumberFormat
import java.util.Locale

class PGFitCoachWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_ADD_WATER = "com.pgfitcoach.app.WIDGET_ADD_WATER"
        const val PREFS = "pg_fitcoach_prefs"

        fun updateAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, PGFitCoachWidget::class.java))
            if (ids.isNotEmpty()) {
                for (id in ids) renderWidget(context, mgr, id)
            }
        }

        private fun renderWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val calLeft = p.getInt("w_cal_left", 1800)
            val pro = p.getFloat("w_pro", 0f)
            val proTgt = p.getInt("w_pro_tgt", 110)
            val water = p.getFloat("w_water", 0f)

            val views = RemoteViews(context.packageName, R.layout.widget_pg_fitcoach)
            val fmt = NumberFormat.getIntegerInstance(Locale.US)
            views.setTextViewText(
                R.id.widget_cal_left,
                if (calLeft >= 0) fmt.format(calLeft) else "+${fmt.format(-calLeft)}"
            )
            views.setTextViewText(
                R.id.widget_meta,
                String.format(Locale.US, "P %.0f/%dg  ·  Water %.1fL", pro, proTgt, water)
            )

            // Tap widget card -> open app
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPi = PendingIntent.getActivity(
                context, 401, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            // Tap +250 ml -> log water immediately and queue delta for WebView sync
            val waterIntent = Intent(context, PGFitCoachWidget::class.java).apply {
                action = ACTION_ADD_WATER
            }
            val waterPi = PendingIntent.getBroadcast(
                context, 402, waterIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_add_water, waterPi)

            mgr.updateAppWidget(widgetId, views)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) renderWidget(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_ADD_WATER) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val newWater = ((p.getFloat("w_water", 0f) + 0.25f) * 100).toInt() / 100f
            val pendingDelta = ((p.getFloat("w_pending_water_delta", 0f) + 0.25f) * 100).toInt() / 100f
            p.edit()
                .putFloat("w_water", newWater)
                .putFloat("w_pending_water_delta", pendingDelta)
                .apply()
            updateAll(context)
        }
    }
}
