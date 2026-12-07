package com.example.watch

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** All app settings and step history, kept in one SharedPreferences file. */
object Store {
    private fun p(c: Context) = c.getSharedPreferences("watch", Context.MODE_PRIVATE)

    // ---- watch face / DND ----
    fun face(c: Context) = p(c).getInt("face", 0)
    fun setFace(c: Context, v: Int) = p(c).edit().putInt("face", v).apply()
    fun dnd(c: Context) = p(c).getBoolean("dnd", false)
    fun setDnd(c: Context, v: Boolean) = p(c).edit().putBoolean("dnd", v).apply()

    // ---- steps (counted by the phone's step sensor) ----
    fun goal(c: Context) = p(c).getInt("goal", 6000)
    fun setGoal(c: Context, v: Int) = p(c).edit().putInt("goal", v.coerceIn(1000, 50000)).apply()

    private fun dayKey(offset: Int): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -offset)
        return SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.time)
    }

    /** Called with the sensor's "steps since boot". Returns today's steps. */
    fun addSteps(c: Context, total: Long): Int {
        val sp = p(c)
        val ed = sp.edit()
        val today = dayKey(0)
        var day = sp.getString("steps_day", today) ?: today
        var steps = sp.getInt("steps_today", 0)
        val last = sp.getLong("steps_last", -1L)
        if (day != today) { ed.putInt("h_$day", steps); steps = 0; day = today }
        val delta = if (last < 0) 0L else if (total >= last) total - last else total   // total < last = phone rebooted
        steps += delta.toInt()
        ed.putString("steps_day", day).putInt("steps_today", steps).putLong("steps_last", total).apply()
        return steps
    }

    private fun stepsFor(c: Context, key: String): Int {
        val sp = p(c)
        return if (sp.getString("steps_day", "") == key) sp.getInt("steps_today", 0) else sp.getInt("h_$key", 0)
    }

    fun stepsToday(c: Context) = stepsFor(c, dayKey(0))

    /** Last 7 days, oldest first: (weekday label, steps). */
    fun history(c: Context): List<Pair<String, Int>> = (6 downTo 0).map { off ->
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -off)
        val key = SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.time)
        SimpleDateFormat("EEE", Locale.getDefault()).format(cal.time) to stepsFor(c, key)
    }

    // ---- alarm ----
    fun alarmOn(c: Context) = p(c).getBoolean("alarm_on", false)
    fun alarmHour(c: Context) = p(c).getInt("alarm_h", 7)
    fun alarmMin(c: Context) = p(c).getInt("alarm_m", 0)
    fun setAlarmOn(c: Context, v: Boolean) = p(c).edit().putBoolean("alarm_on", v).apply()
    fun setAlarm(c: Context, h: Int, m: Int) = p(c).edit().putInt("alarm_h", h).putInt("alarm_m", m).apply()

    // ---- reminders ----
    fun waterMin(c: Context) = p(c).getInt("water_min", 0)          // 0 = off
    fun setWaterMin(c: Context, v: Int) = p(c).edit().putInt("water_min", v).apply()
    fun moveOn(c: Context) = p(c).getBoolean("move_on", false)
    fun setMoveOn(c: Context, v: Boolean) = p(c).edit().putBoolean("move_on", v).apply()

    // ---- location (saved by the app when it is open, used for weather) ----
    fun hasLoc(c: Context) = p(c).contains("lat")
    fun lat(c: Context) = p(c).getString("lat", "0") ?: "0"
    fun lon(c: Context) = p(c).getString("lon", "0") ?: "0"
    fun setLoc(c: Context, lat: Double, lon: Double) =
        p(c).edit().putString("lat", lat.toString()).putString("lon", lon.toString()).apply()

    // ---- which apps may send notifications to the watch ----
    fun seenApps(c: Context): List<Pair<String, String>> =
        (p(c).getStringSet("seen", emptySet<String>()) ?: emptySet<String>())
            .mapNotNull {
                val i = it.indexOf('|')
                if (i > 0) it.substring(0, i) to it.substring(i + 1) else null
            }
            .sortedBy { it.second.lowercase() }

    fun noteApp(c: Context, pkg: String, label: String) {
        val cur = HashSet<String>(p(c).getStringSet("seen", emptySet<String>()) ?: emptySet<String>())
        if (cur.none { it.startsWith("$pkg|") }) {
            cur.add("$pkg|$label")
            p(c).edit().putStringSet("seen", cur).apply()
        }
    }

    fun isBlocked(c: Context, pkg: String): Boolean =
        (p(c).getStringSet("blocked", emptySet<String>()) ?: emptySet<String>()).contains(pkg)

    fun setBlocked(c: Context, pkg: String, blocked: Boolean) {
        val cur = HashSet<String>(p(c).getStringSet("blocked", emptySet<String>()) ?: emptySet<String>())
        if (blocked) cur.add(pkg) else cur.remove(pkg)
        p(c).edit().putStringSet("blocked", cur).apply()
    }
}
