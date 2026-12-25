package com.pgfitcoach.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object ReminderScheduler {
    const val CHANNEL_ID = "pg_fitcoach_reminders"
    const val PREFS = "pg_fitcoach_prefs"

    private data class Slot(val reqCode: Int, val hour: Int, val minute: Int, val title: String, val body: String, val key: String)

    private val WATER_SLOTS = listOf(
        Slot(301, 11, 0, "Paani Check-in", "250–500 ml paani pi lo — 3L goal track pe rakho.", "water"),
        Slot(302, 15, 0, "Afternoon Hydration", "Ek glass paani pi lo — afternoon slump kam hoga.", "water"),
        Slot(303, 18, 0, "Evening Water Reminder", "Dinner se pehle paani ka target check karo.", "water")
    )
    private val LUNCH_SLOT = Slot(304, 13, 30, "Lunch Time", "High-protein lunch log karo (soya / eggs / chicken). Bahar khaya ho toh smart adjust karein!", "lunch")
    private val WALK_SLOT = Slot(305, 20, 15, "Dinner + 20m Walk", "Light dinner (no roti+rice) ke baad 20–30 min brisk walk zaroor!", "walk")

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Diet & Habit Reminders",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Daily PG FitCoach water, lunch, and post-dinner walk reminders"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun applyFromPrefs(context: Context) {
        ensureChannel(context)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val waterOn = p.getBoolean("rem_water", false)
        val lunchOn = p.getBoolean("rem_lunch", false)
        val walkOn = p.getBoolean("rem_walk", false)

        WATER_SLOTS.forEach { if (waterOn) scheduleSlot(context, it) else cancelSlot(context, it.reqCode) }
        if (lunchOn) scheduleSlot(context, LUNCH_SLOT) else cancelSlot(context, LUNCH_SLOT.reqCode)
        if (walkOn) scheduleSlot(context, WALK_SLOT) else cancelSlot(context, WALK_SLOT.reqCode)
    }

    fun setSettings(context: Context, water: Boolean, lunch: Boolean, walk: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("rem_water", water)
            .putBoolean("rem_lunch", lunch)
            .putBoolean("rem_walk", walk)
            .apply()
        applyFromPrefs(context)
    }

    private fun scheduleSlot(context: Context, slot: Slot) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("id", slot.reqCode)
            putExtra("title", slot.title)
            putExtra("body", slot.body)
        }
        val pi = PendingIntent.getBroadcast(
            context, slot.reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, slot.hour)
            set(Calendar.MINUTE, slot.minute)
            set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        am.setInexactRepeating(
            AlarmManager.RTC_WAKEUP,
            cal.timeInMillis,
            AlarmManager.INTERVAL_DAY,
            pi
        )
    }

    private fun cancelSlot(context: Context, reqCode: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context, reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }
}
