package com.example.watch

import android.Manifest
import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Dark + amber UI inspired by Clockology: Home / Steps / Faces / Tools / Setup. */
class MainActivity : Activity() {

    private val BG = Color.parseColor("#0B0B0D")
    private val BAR = Color.parseColor("#141416")
    private val CARD = Color.parseColor("#1C1C1F")
    private val AMBER = Color.parseColor("#F5A623")
    private val SUB = Color.parseColor("#9A9AA0")
    private val GREEN = Color.parseColor("#34C759")
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private val perms = buildList {
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)          // weather
        if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)   // step counter
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: FrameLayout
    private val tabLabels = ArrayList<TextView>()
    private var tab = 0
    private var watchView: WatchView? = null
    private var statusText: TextView? = null
    private var weatherLabel: TextView? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (tab == 0) {
                watchView?.invalidate()
                statusText?.text = statusLine()
                weatherLabel?.text = WatchService.weatherText
            }
            ui.postDelayed(this, 1000)
        }
    }

    // ---------------- small helpers ----------------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, radius: Int, stroke: Int = 0, strokeDp: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (stroke != 0) setStroke(dp(strokeDp), stroke)
        }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun lp(w: Int, h: Int, top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(CARD, 20)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun page(): Pair<ScrollView, LinearLayout> {
        val sv = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        sv.addView(col)
        return Pair(sv, col)
    }

    private fun bigButton(label: String, filled: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label; textSize = 16f; gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (filled) Color.BLACK else AMBER)
            background = if (filled) shape(AMBER, 18) else shape(Color.TRANSPARENT, 18, AMBER, 2)
            setPadding(0, dp(15), 0, dp(15))
            setOnClickListener { onClick() }
        }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (selected) Color.BLACK else SUB)
            background = if (selected) shape(AMBER, 16) else shape(Color.TRANSPARENT, 16, SUB, 1)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setOnClickListener { onClick() }
        }

    private fun sw(checked: Boolean, onChange: (Boolean) -> Unit): Switch = Switch(this).apply {
        isChecked = checked
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(AMBER, Color.parseColor("#B0B0B5")))
        trackTintList = ColorStateList(states, intArrayOf(Color.parseColor("#80F5A623"), Color.parseColor("#44FFFFFF")))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun tile(title: String, value: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = shape(CARD, 18)
        setPadding(dp(8), dp(14), dp(8), dp(14))
        addView(tv(value, 18f, Color.WHITE, true))
        addView(tv(title, 11f, SUB))
    }

    private fun tileRow(vararg tiles: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for ((i, t) in tiles.withIndex()) {
            val p = LinearLayout.LayoutParams(0, WRAP, 1f)
            if (i > 0) p.leftMargin = dp(8)
            addView(t, p)
        }
    }

    private fun ensureService() {
        if (WatchService.instance == null) startForegroundService(Intent(this, WatchService::class.java))
    }

    private fun statusLine(): String =
        if (WatchService.instance == null) "Service stopped. Open Setup and start it."
        else WatchService.linkStatus

    private fun phoneBattery(): Int {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (l < 0) -1 else l * 100 / s
    }

    private fun fmt(n: Int) = String.format(Locale.getDefault(), "%,d", n)

    /** Save the phone's last known location (only possible while the app is visible); weather uses it. */
    private fun saveLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            val lm = getSystemService(LocationManager::class.java)
            var best: Location? = null
            for (pv in lm.getProviders(true)) {
                val l = lm.getLastKnownLocation(pv) ?: continue
                val b = best
                if (b == null || l.time > b.time) best = l
            }
            val fin = best
            if (fin != null) Store.setLoc(this, fin.latitude, fin.longitude)
        } catch (_: SecurityException) {}
    }

    // ---------------- custom views ----------------
    inner class WatchView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2
            val linked = WatchService.instance?.isLinked() == true
            p.style = Paint.Style.FILL
            p.color = Color.parseColor("#2A2A2E")
            c.drawRoundRect(RectF(cx - dp(42), 0f, cx + dp(42), h), dp(18).toFloat(), dp(18).toFloat(), p)
            val bw = dp(76).toFloat(); val bh = dp(92).toFloat()
            val r = RectF(cx - bw, h / 2 - bh, cx + bw, h / 2 + bh)
            p.color = Color.parseColor("#3A3A3F")
            c.drawRoundRect(r, dp(36).toFloat(), dp(36).toFloat(), p)
            val s = RectF(r.left + dp(6), r.top + dp(6), r.right - dp(6), r.bottom - dp(6))
            p.color = Color.BLACK
            c.drawRoundRect(s, dp(30).toFloat(), dp(30).toFloat(), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat()
            p.color = if (linked) AMBER else Color.parseColor("#55555A")
            c.drawRoundRect(s, dp(30).toFloat(), dp(30).toFloat(), p)

            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            val now = Date()
            p.color = Color.WHITE; p.textSize = dp(46).toFloat()
            c.drawText(SimpleDateFormat("HH:mm", Locale.getDefault()).format(now), cx, h / 2 + dp(10), p)
            p.color = AMBER; p.textSize = dp(14).toFloat()
            c.drawText(SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(now).uppercase(), cx, h / 2 - dp(44), p)
            p.color = if (linked) GREEN else SUB; p.textSize = dp(12).toFloat()
            c.drawText(if (linked) "CONNECTED" else "SEARCHING", cx, h / 2 + dp(48), p)
        }
    }

    inner class FaceView(ctx: Context, private val analog: Boolean) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        private fun hand(c: Canvas, cx: Float, cy: Float, deg: Float, len: Float, wd: Float, col: Int) {
            val a = Math.toRadians(deg.toDouble())
            p.color = col; p.strokeWidth = wd; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(cx, cy, cx + (len * Math.sin(a)).toFloat(), cy - (len * Math.cos(a)).toFloat(), p)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.style = Paint.Style.FILL; p.color = Color.BLACK
            c.drawRoundRect(RectF(0f, 0f, w, h), dp(18).toFloat(), dp(18).toFloat(), p)
            val cx = w / 2; val cy = h / 2
            if (analog) {
                val r = minOf(w, h) / 2 - dp(10)
                p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat(); p.color = Color.WHITE
                c.drawCircle(cx, cy, r, p)
                for (i in 0 until 12) {
                    val a = Math.toRadians(i * 30.0)
                    val l = if (i % 3 == 0) dp(8) else dp(4)
                    c.drawLine(
                        cx + ((r - l) * Math.sin(a)).toFloat(), cy - ((r - l) * Math.cos(a)).toFloat(),
                        cx + (r * Math.sin(a)).toFloat(), cy - (r * Math.cos(a)).toFloat(), p
                    )
                }
                hand(c, cx, cy, 305f, r * 0.5f, dp(4).toFloat(), Color.WHITE)
                hand(c, cx, cy, 54f, r * 0.8f, dp(3).toFloat(), Color.WHITE)
                hand(c, cx, cy, 180f, r * 0.85f, dp(2).toFloat(), AMBER)
            } else {
                p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.DEFAULT_BOLD
                p.color = Color.WHITE; p.textSize = dp(34).toFloat()
                c.drawText("10:09", cx, cy + dp(10), p)
                p.color = AMBER; p.textSize = dp(11).toFloat()
                c.drawText("MON 07 DEC", cx, cy - dp(26), p)
                p.color = SUB
                c.drawText("S:2218  24C", cx, cy + dp(34), p)
            }
        }
    }

    inner class StepsRing(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val cx = w / 2; val cy = h / 2
            val r = minOf(w, h) / 2 - dp(16)
            val steps = Store.stepsToday(context); val goal = Store.goal(context)
            val frac = minOf(1f, steps.toFloat() / goal)
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(14).toFloat(); p.strokeCap = Paint.Cap.ROUND
            p.color = Color.parseColor("#2A2A2E")
            c.drawCircle(cx, cy, r, p)
            p.color = if (frac >= 1f) GREEN else AMBER
            if (frac > 0f) c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * frac, false, p)
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD
            p.color = Color.WHITE; p.textSize = dp(40).toFloat()
            c.drawText(fmt(steps), cx, cy + dp(8), p)
            p.color = SUB; p.textSize = dp(13).toFloat(); p.typeface = Typeface.DEFAULT
            c.drawText("of " + fmt(goal) + " steps", cx, cy + dp(32), p)
            p.color = AMBER; p.textSize = dp(12).toFloat(); p.typeface = Typeface.DEFAULT_BOLD
            c.drawText("TODAY", cx, cy - dp(34), p)
        }
    }

    inner class BarChart(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val data = Store.history(context); val goal = Store.goal(context)
            val maxV = maxOf(goal, data.maxOf { it.second }, 1)
            val w = width.toFloat(); val h = height.toFloat()
            val labelH = dp(22).toFloat(); val chartH = h - labelH
            val slot = w / data.size
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(1).toFloat(); p.color = SUB
            p.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
            val gy = chartH - chartH * goal / maxV
            c.drawLine(0f, gy, w, gy, p)
            p.pathEffect = null
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.textSize = dp(10).toFloat()
            for (i in data.indices) {
                val v = data[i].second
                val bh = maxOf(chartH * v / maxV, dp(2).toFloat())
                p.color = if (v >= goal) GREEN else if (i == data.size - 1) AMBER else Color.parseColor("#7A5A1E")
                c.drawRoundRect(RectF(i * slot + slot * 0.2f, chartH - bh, (i + 1) * slot - slot * 0.2f, chartH),
                    dp(5).toFloat(), dp(5).toFloat(), p)
                p.color = if (i == data.size - 1) Color.WHITE else SUB
                c.drawText(data[i].first, i * slot + slot / 2, h - dp(6), p)
            }
        }
    }

    // ---------------- tabs ----------------
    private fun homeView(): View {
        val (sv, col) = page()
        val c = card()
        val wv = WatchView(this)
        watchView = wv
        c.addView(wv, lp(MATCH, dp(240)))
        val st = tv(statusLine(), 14f, SUB).apply { gravity = Gravity.CENTER }
        statusText = st
        c.addView(st, lp(MATCH, WRAP, 8))
        col.addView(c, lp(MATCH, WRAP))

        col.addView(bigButton("Sync everything", true) {
            ensureService(); saveLocation(); WatchService.instance?.ensureSteps(); WatchService.instance?.syncNow()
        }, lp(MATCH, WRAP, 16))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("Test message", false) { WatchService.instance?.sendTest() },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        row.addView(bigButton("Reconnect", false) { ensureService(); WatchService.instance?.reconnect() },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        col.addView(row, lp(MATCH, WRAP, 12))

        val bat = phoneBattery()
        col.addView(tileRow(
            tile("STEPS", fmt(Store.stepsToday(this))),
            tile("GOAL", (Store.stepsToday(this) * 100 / Store.goal(this)).toString() + "%"),
            tile("PHONE", if (bat >= 0) "$bat%" else "--")
        ), lp(MATCH, WRAP, 16))

        val wc = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(CARD, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val wcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wcol.addView(tv("WEATHER", 11f, AMBER, true))
        val wl = tv(WatchService.weatherText, 16f, Color.WHITE, true)
        weatherLabel = wl
        wcol.addView(wl)
        wc.addView(wcol, LinearLayout.LayoutParams(0, WRAP, 1f))
        wc.addView(tv("Refresh", 14f, AMBER, true).apply {
            setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener { saveLocation(); WatchService.instance?.updateWeather() }
        })
        col.addView(wc, lp(MATCH, WRAP, 12))
        return sv
    }

    private fun stepsView(): View {
        val (sv, col) = page()
        col.addView(tv("ACTIVITY", 14f, AMBER, true))
        col.addView(tv("Counted by your phone's step sensor", 13f, SUB), lp(MATCH, WRAP, 4))

        val rc = card()
        rc.addView(StepsRing(this), lp(MATCH, dp(230)))
        col.addView(rc, lp(MATCH, WRAP, 12))

        val steps = Store.stepsToday(this)
        col.addView(tileRow(
            tile("DISTANCE", String.format(Locale.getDefault(), "%.2f km", steps * 0.00075)),
            tile("CALORIES", "${(steps * 0.04).toInt()} kcal"),
            tile("GOAL", "${steps * 100 / Store.goal(this)}%")
        ), lp(MATCH, WRAP, 12))

        val cc = card()
        cc.addView(tv("LAST 7 DAYS", 12f, AMBER, true))
        cc.addView(BarChart(this), lp(MATCH, dp(160), 8))
        col.addView(cc, lp(MATCH, WRAP, 12))

        val gc = card()
        gc.addView(tv("Daily goal: " + fmt(Store.goal(this)) + " steps", 16f, Color.WHITE, true))
        val grow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        grow.addView(bigButton("-500", false) {
            Store.setGoal(this, Store.goal(this) - 500); WatchService.instance?.sendSteps(); showTab(1)
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        grow.addView(bigButton("+500", false) {
            Store.setGoal(this, Store.goal(this) + 500); WatchService.instance?.sendSteps(); showTab(1)
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        gc.addView(grow, lp(MATCH, WRAP, 10))
        col.addView(gc, lp(MATCH, WRAP, 12))

        val ok = Build.VERSION.SDK_INT < 29 ||
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        if (!ok) col.addView(tv("Allow 'Physical activity' in Setup so steps can be counted.", 13f, AMBER), lp(MATCH, WRAP, 12))
        return sv
    }

    private fun facesView(): View {
        val (sv, col) = page()
        col.addView(tv("WATCH FACES", 14f, AMBER, true))
        col.addView(tv("Tap a face to send it to your watch", 13f, SUB), lp(MATCH, WRAP, 4))

        val selected = Store.face(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val names = listOf("Digital", "Analog")
        for (i in 0..1) {
            val cd = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = shape(CARD, 20, if (i == selected) AMBER else 0, 2)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener {
                    Store.setFace(this@MainActivity, i)
                    WatchService.instance?.sendFace()
                    showTab(2)
                }
            }
            cd.addView(FaceView(this, i == 1), lp(MATCH, dp(130)))
            cd.addView(tv(names[i], 16f, Color.WHITE, true), lp(MATCH, WRAP, 10))
            cd.addView(tv(if (i == selected) "Applied" else "Tap to apply", 12f,
                if (i == selected) AMBER else SUB), lp(MATCH, WRAP, 2))
            val params = LinearLayout.LayoutParams(0, WRAP, 1f)
            if (i == 0) params.rightMargin = dp(6) else params.leftMargin = dp(6)
            row.addView(cd, params)
        }
        col.addView(row, lp(MATCH, WRAP, 16))
        return sv
    }

    private fun toolsView(): View {
        val (sv, col) = page()

        // ---- alarm ----
        col.addView(tv("ALARM", 14f, AMBER, true))
        val ac = card()
        val arow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val atxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val timeView = tv(String.format("%02d:%02d", Store.alarmHour(this), Store.alarmMin(this)), 38f, Color.WHITE, true)
        atxt.addView(timeView)
        atxt.addView(tv("Tap the time to change it", 12f, SUB))
        atxt.setOnClickListener {
            TimePickerDialog(this, TimePickerDialog.OnTimeSetListener { _, h, m ->
                Store.setAlarm(this, h, m)
                WatchService.instance?.sendAlarm()
                showTab(3)
            }, Store.alarmHour(this), Store.alarmMin(this), true).show()
        }
        arow.addView(atxt, LinearLayout.LayoutParams(0, WRAP, 1f))
        arow.addView(sw(Store.alarmOn(this)) { v ->
            Store.setAlarmOn(this, v); WatchService.instance?.sendAlarm()
        })
        ac.addView(arow)
        col.addView(ac, lp(MATCH, WRAP, 8))

        // ---- reminders ----
        col.addView(tv("REMINDERS", 14f, AMBER, true), lp(MATCH, WRAP, 20))
        val rc = card()
        rc.addView(tv("Drink water", 16f, Color.WHITE, true))
        rc.addView(tv("Sends a reminder to your watch (8:00 to 22:00)", 12f, SUB))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val opts = listOf(0 to "Off", 30 to "30m", 60 to "1h", 90 to "90m", 120 to "2h")
        for ((i, o) in opts.withIndex()) {
            val p = LinearLayout.LayoutParams(0, WRAP, 1f)
            if (i > 0) p.leftMargin = dp(6)
            chips.addView(chip(o.second, Store.waterMin(this) == o.first) {
                Store.setWaterMin(this, o.first); showTab(3)
            }, p)
        }
        rc.addView(chips, lp(MATCH, WRAP, 10))
        val mrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val mtxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mtxt.addView(tv("Move reminder", 16f, Color.WHITE, true))
        mtxt.addView(tv("Nudges you if you've been still for an hour", 12f, SUB))
        mrow.addView(mtxt, LinearLayout.LayoutParams(0, WRAP, 1f))
        mrow.addView(sw(Store.moveOn(this)) { v -> Store.setMoveOn(this, v) })
        rc.addView(mrow, lp(MATCH, WRAP, 16))
        col.addView(rc, lp(MATCH, WRAP, 8))

        // ---- watch controls ----
        col.addView(tv("WATCH", 14f, AMBER, true), lp(MATCH, WRAP, 20))
        val dc = card()
        val drow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dtxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dtxt.addView(tv("Do Not Disturb", 16f, Color.WHITE, true))
        dtxt.addView(tv("Mutes vibration on the watch (alarm still rings)", 12f, SUB))
        drow.addView(dtxt, LinearLayout.LayoutParams(0, WRAP, 1f))
        drow.addView(sw(Store.dnd(this)) { v -> Store.setDnd(this, v); WatchService.instance?.sendDnd() })
        dc.addView(drow)
        dc.addView(bigButton("Find my watch", false) {
            ensureService(); WatchService.instance?.findWatch()
        }, lp(MATCH, WRAP, 14))
        col.addView(dc, lp(MATCH, WRAP, 8))

        // ---- notification apps ----
        col.addView(tv("NOTIFICATION APPS", 14f, AMBER, true), lp(MATCH, WRAP, 20))
        val nc = card()
        val apps = Store.seenApps(this)
        if (apps.isEmpty()) {
            nc.addView(tv("Apps appear here after they send you a notification. Switch off the ones you don't want on the watch.", 13f, SUB))
        } else {
            for ((i, a) in apps.withIndex()) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(tv(a.second, 15f, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
                r.addView(sw(!Store.isBlocked(this, a.first)) { v -> Store.setBlocked(this, a.first, !v) })
                nc.addView(r, lp(MATCH, WRAP, if (i == 0) 0 else 10))
            }
        }
        col.addView(nc, lp(MATCH, WRAP, 8))
        return sv
    }

    private fun row(title: String, sub: String, done: Boolean, onClick: () -> Unit): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(CARD, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
        }
        val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(tv(title, 16f, Color.WHITE, true))
        txt.addView(tv(sub, 12f, SUB))
        r.addView(txt, LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(tv(if (done) "✓" else "›", 24f, if (done) GREEN else AMBER, true))
        return r
    }

    private fun permsGranted() = perms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun notifAccess(): Boolean =
        Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true

    private fun batteryOk(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun settingsView(): View {
        val (sv, col) = page()
        col.addView(tv("SETUP", 14f, AMBER, true))
        col.addView(row("Permissions", "Phone, Bluetooth, activity, location", permsGranted()) {
            requestPermissions(perms.toTypedArray(), 1)
        }, lp(MATCH, WRAP, 10))
        col.addView(row("Notification access", "Lets the watch show your messages", notifAccess()) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }, lp(MATCH, WRAP, 10))
        val running = WatchService.instance != null
        col.addView(row(if (running) "Watch service: running" else "Watch service: stopped",
            if (running) "Tap to stop" else "Tap to start", running) {
            if (WatchService.instance != null) stopService(Intent(this, WatchService::class.java))
            else startForegroundService(Intent(this, WatchService::class.java))
            ui.postDelayed({ showTab(4) }, 500)
        }, lp(MATCH, WRAP, 10))
        col.addView(row("Battery optimisation", "Keep the app alive in the background", batteryOk()) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }, lp(MATCH, WRAP, 10))
        col.addView(tv("Tip: allow 'Physical activity' for steps and 'Location' (once) for weather.", 12f, SUB), lp(MATCH, WRAP, 16))
        return sv
    }

    private fun showTab(i: Int) {
        tab = i
        watchView = null; statusText = null; weatherLabel = null
        body.removeAllViews()
        val v = when (i) { 0 -> homeView(); 1 -> stepsView(); 2 -> facesView(); 3 -> toolsView(); else -> settingsView() }
        body.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        for (k in tabLabels.indices) tabLabels[k].setTextColor(if (k == i) AMBER else SUB)
    }

    // ---------------- activity ----------------
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = BG
        window.navigationBarColor = BAR

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
        }
        head.addView(tv("WATCH LINK", 24f, AMBER, true))
        head.addView(tv("ESP32 smart watch", 13f, SUB))
        root.addView(head, lp(MATCH, WRAP))

        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(BAR)
            setPadding(0, dp(8), 0, dp(8))
        }
        val icons = listOf("⌂", "◔", "◐", "✦", "⚙")
        val names = listOf("Home", "Steps", "Faces", "Tools", "Setup")
        for (i in 0..4) {
            val t = tv(icons[i] + "\n" + names[i], 11f, SUB, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { showTab(i) }
            }
            tabLabels.add(t)
            bar.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        root.addView(bar, lp(MATCH, WRAP))

        setContentView(root)
        showTab(0)
    }

    override fun onResume() {
        super.onResume()
        saveLocation()
        WatchService.instance?.ensureSteps()
        showTab(tab)
        ui.post(ticker)
    }

    override fun onPause() { ui.removeCallbacks(ticker); super.onPause() }
}
