package com.example.watch

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.view.KeyEvent
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class WatchService : Service() {

    companion object {
        var instance: WatchService? = null
        @Volatile var linkStatus: String = "Not started"
        @Volatile var weatherText: String = "No weather yet"
        @Volatile var weatherTemp: Int = 0
        @Volatile var weatherCat: Int = -1

        val SVC: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val RX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")   // phone -> watch
        val TX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")   // watch -> phone
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val WEATHER_NAMES = arrayOf("Clear", "Cloudy", "Fog", "Rain", "Snow", "Storm")

        /** ASCII only, no '|' (the OLED font is Latin; emoji / Hindi / Gujarati can't be drawn). */
        fun clean(s: String, max: Int): String = buildString {
            for (ch in s) {
                if (ch == '\n') append(' ')
                else if (ch.code in 32..126 && ch != '|') append(ch)
            }
        }.take(max)

        /** Open-Meteo weather code -> 0 clear, 1 cloudy, 2 fog, 3 rain, 4 snow, 5 storm */
        fun weatherCategory(code: Int): Int = when (code) {
            0, 1 -> 0
            2, 3 -> 1
            45, 48 -> 2
            in 51..67, in 80..82 -> 3
            in 71..77, 85, 86 -> 4
            in 95..99 -> 5
            else -> 1
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private val outQ = java.util.ArrayDeque<String>()
    private var busy = false
    private var ready = false
    private var scanning = false
    private var notifyStarted = false
    private var lastCall = TelephonyManager.CALL_STATE_IDLE
    private var ringtone: Ringtone? = null

    // steps / reminders
    private var stepSensorOn = false
    private var lastStepSend = 0L
    private var tickCount = 0
    private var lastWater = System.currentTimeMillis()
    private var lastMoveAt = System.currentTimeMillis()
    private var lastMoveSteps = 0

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("watch", "Watch link", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "watch")
            .setContentTitle("Smartwatch link running")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
        getSystemService(TelephonyManager::class.java).listen(phoneListener, PhoneStateListener.LISTEN_CALL_STATE)
        lastMoveSteps = Store.stepsToday(this)
        ensureSteps()
        startScan()
        main.postDelayed(ticker, 60_000)
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacksAndMessages(null)
        getSystemService(TelephonyManager::class.java).listen(phoneListener, PhoneStateListener.LISTEN_NONE)
        try { getSystemService(SensorManager::class.java).unregisterListener(stepListener) } catch (_: Exception) {}
        stopScan(); gatt?.close()
        super.onDestroy()
    }

    // ---------------- BLE scan / connect ----------------
    private fun startScan() {
        val bt = getSystemService(BluetoothManager::class.java).adapter ?: return
        if (!bt.isEnabled || scanning) return
        val f = ScanFilter.Builder().setServiceUuid(ParcelUuid(SVC)).build()
        val s = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        bt.bluetoothLeScanner.startScan(listOf(f), s, scanCb)
        scanning = true
        linkStatus = "Scanning for watch..."
    }

    private fun stopScan() {
        if (!scanning) return
        getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner?.stopScan(scanCb)
        scanning = false
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            if (!scanning || gatt != null) return      // ignore duplicate results
            stopScan()
            linkStatus = "Found watch, connecting..."
            gatt = r.device.connectGatt(this@WatchService, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        }
    }

    private fun markReady() {
        if (ready) return
        ready = true
        linkStatus = "Connected"
        sendAll()
        updateWeather()
    }

    private fun enableNotify(g: BluetoothGatt) {
        if (notifyStarted) return
        notifyStarted = true
        val tx = g.getService(SVC)?.getCharacteristic(TX)
        val d = tx?.getDescriptor(CCCD)
        if (tx == null || d == null) { markReady(); return }
        g.setCharacteristicNotification(tx, true)
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (!g.writeDescriptor(d)) markReady()
        main.postDelayed({ markReady() }, 2000)     // fallback if the descriptor callback never comes
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { linkStatus = "Link up, discovering..." }
                main.postDelayed({ g.discoverServices() }, 600)
            } else {
                main.post {
                    ready = false; notifyStarted = false; rx = null; busy = false; outQ.clear()
                    g.close()
                    if (gatt === g) gatt = null
                    linkStatus = "Disconnected, rescanning..."
                    main.postDelayed({ startScan() }, 2000)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val s = g.getService(SVC)
            if (s == null) { main.post { linkStatus = "Watch service not found (status $status)" }; return }
            rx = s.getCharacteristic(RX)
            main.post { linkStatus = "Setting up..." }
            g.requestMtu(185)
            main.postDelayed({ enableNotify(g) }, 1500)   // in case onMtuChanged never fires
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { main.post { enableNotify(g) } }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post { markReady() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post { busy = false; pump() }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val cmd = String(c.value).trim()
            main.post { handleCmd(cmd) }
        }
    }

    // ---------------- send queue ----------------
    fun send(s: String) {
        main.post {
            if (!ready) return@post
            outQ.add(s); pump()
        }
    }

    private fun pump() {
        if (busy) return
        val m = outQ.poll() ?: return
        val c = rx ?: return
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        c.value = m.toByteArray(Charsets.US_ASCII)
        busy = gatt?.writeCharacteristic(c) == true
        if (!busy) pump()
    }

    fun isLinked() = ready

    // ---------------- things we tell the watch ----------------
    fun sendNotif(app: String, title: String, text: String) =
        send("N|${clean(app, 14)}|${clean(title, 22)}|${clean(text, 110)}")

    fun sendMusic(title: String, artist: String) =
        send("M|${clean(title, 38)}|${clean(artist, 30)}")

    private fun sendTime() {
        val now = System.currentTimeMillis()
        send("T|" + (now + TimeZone.getDefault().getOffset(now)) / 1000)   // local epoch
    }

    fun sendFace() { send("F|" + Store.face(this)) }
    fun sendSteps() { send("S|${Store.stepsToday(this)}|${Store.goal(this)}") }
    fun sendDnd() { send("D|" + if (Store.dnd(this)) 1 else 0) }
    fun sendAlarm() {
        send("A|${Store.alarmHour(this)}|${Store.alarmMin(this)}|${if (Store.alarmOn(this)) 1 else 0}")
    }
    fun sendWeather() { if (weatherCat >= 0) send("W|$weatherTemp|$weatherCat") }

    fun sendBattery() {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (lv >= 0) send("B|" + lv * 100 / sc)
    }

    fun sendAll() {
        sendTime(); sendFace(); sendSteps(); sendBattery(); sendAlarm(); sendDnd(); sendWeather()
    }

    fun syncNow() {
        main.post {
            if (ready) { sendAll(); updateWeather() }
            else if (gatt == null) startScan()
        }
    }

    fun sendTest() = sendNotif("Watch Link", "Test message", "Hello from your phone!")
    fun findWatch() { send("V|2000") }

    fun reconnect() {
        main.post { val g = gatt; if (g != null) g.disconnect() else startScan() }
    }

    // ---------------- steps (phone's step counter sensor) ----------------
    fun ensureSteps() {
        if (stepSensorOn) return
        if (Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        val sm = getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        sm.registerListener(stepListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        stepSensorOn = true
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            Store.addSteps(this@WatchService, e.values[0].toLong())
            val now = System.currentTimeMillis()
            if (now - lastStepSend > 5000) { lastStepSend = now; sendSteps() }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    // ---------------- weather (Open-Meteo, no key needed) ----------------
    fun updateWeather() {
        if (!Store.hasLoc(this)) { weatherText = "Open the app once with Location allowed"; return }
        val lat = Store.lat(this); val lon = Store.lon(this)
        Thread {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code")
                val con = url.openConnection() as HttpURLConnection
                con.connectTimeout = 8000; con.readTimeout = 8000
                val txt = con.inputStream.bufferedReader().use { it.readText() }
                con.disconnect()
                val cur = JSONObject(txt).getJSONObject("current")
                val t = Math.round(cur.getDouble("temperature_2m")).toInt()
                val cat = weatherCategory(cur.getInt("weather_code"))
                weatherTemp = t; weatherCat = cat
                weatherText = "$t C   " + WEATHER_NAMES[cat]
                main.post { sendWeather() }
            } catch (e: Exception) {
                weatherText = "Weather unavailable (check internet)"
            }
        }.start()
    }

    // ---------------- periodic work: battery, steps, weather, reminders ----------------
    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            if (ready) { sendBattery(); sendSteps() }
            checkReminders()
            if (tickCount % 30 == 0) updateWeather()
            main.postDelayed(this, 60_000)
        }
    }

    private fun checkReminders() {
        val now = System.currentTimeMillis()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

        val w = Store.waterMin(this)
        if (w > 0 && now - lastWater >= w * 60_000L) {
            lastWater = now
            if (hour in 8..21) sendNotif("Reminder", "Hydration", "Time to drink a glass of water")
        }

        if (Store.moveOn(this) && now - lastMoveAt >= 3_600_000L) {
            val s = Store.stepsToday(this)
            val d = s - lastMoveSteps
            if (d in 0..99 && hour in 9..20) sendNotif("Reminder", "Time to move", "You have been still for an hour. Take a short walk!")
            lastMoveAt = now; lastMoveSteps = s
        }
    }

    // ---------------- phone calls ----------------
    private fun nameFor(num: String): String {
        if (num.isBlank()) return "Unknown"
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num))
        try {
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        } catch (_: Exception) {}
        return num
    }

    private val phoneListener = object : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, number: String?) {
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> {
                    val n = number.orEmpty()
                    send("C|${clean(nameFor(n), 21)}|${clean(n, 21)}")
                }
                TelephonyManager.CALL_STATE_OFFHOOK -> send("CA")
                TelephonyManager.CALL_STATE_IDLE ->
                    if (lastCall != TelephonyManager.CALL_STATE_IDLE) send("CE")
            }
            lastCall = state
        }
    }

    // ---------------- commands from the watch ----------------
    private fun handleCmd(c: String) {
        val tm = getSystemService(TelecomManager::class.java)
        val am = getSystemService(AudioManager::class.java)
        when (c) {
            "ANSWER" -> tm.acceptRingingCall()                 // needs ANSWER_PHONE_CALLS
            "REJECT", "HANGUP" -> tm.endCall()                 // API 28+
            "FIND" -> toggleFind(am)
            "PLAY" -> mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "NEXT" -> mediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            "PREV" -> mediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "VOLU" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            "VOLD" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
        }
    }

    private fun mediaKey(am: AudioManager, code: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun toggleFind(am: AudioManager) {
        if (ringtone?.isPlaying == true) { ringtone?.stop(); return }
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)).apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
        main.postDelayed({ ringtone?.stop() }, 20000)
    }
}
