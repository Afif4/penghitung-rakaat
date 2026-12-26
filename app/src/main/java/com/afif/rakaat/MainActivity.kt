package com.afif.rakaat

import android.animation.ValueAnimator
import android.content.Context
import androidx.appcompat.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.DatePickerDialog
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject
import android.content.res.Configuration
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.OnBackPressedCallback

class RingView(context: Context, private val stroke: Float) : View(context) {

    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = Color.parseColor("#1F5A46")
        strokeCap = Paint.Cap.ROUND
    }

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = Color.parseColor("#F4C95D")
        strokeCap = Paint.Cap.ROUND
    }

    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val pad = stroke
        rect.set(pad, pad, width - pad, height - pad)
        canvas.drawArc(rect, 0f, 360f, false, track)
        if (progress > 0f) {
            canvas.drawArc(rect, -90f, 360f * progress, false, bar)
        }
    }
}

/** Sumber pemicu hitungan. BLE_REMOTE disiapkan untuk smart ring / smartwatch (belum diaktifkan). */
enum class TriggerSource { PROXIMITY, KEY_EVENT, BLE_REMOTE, MANUAL }

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var proximity: Sensor? = null
    private var vibrator: Vibrator? = null

    private var sujud = 0
    private var target = 4
    private var isNear = false
    private var lastCountTime = 0L
    private var prayerMode = false
    private var prayerCounter: TextView? = null
    private var timerText: TextView? = null
    private var sessionStartMillis = 0L
    private var sessionStartElapsed = 0L
    private var sessionDurationMs = 0L
    private var sessionSaved = false
    private var awaitingBaseline = true
    private var hintText: TextView? = null
    private var prayerActions: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private var timerRunnable: Runnable? = null
    private var countdownRunnable: Runnable? = null
    private var selectedPrayer = "Subuh"
    private var tvPrayerChecklist: TextView? = null
    private val farduPrayers = listOf("Subuh", "Zuhur", "Asar", "Magrib", "Isya")
    private val sunnahPrayers = listOf("Istikharah", "Hajat", "Taubat", "Tasbih")
    private val prayers = farduPrayers + sunnahPrayers
    private val prayerTargets = mapOf("Subuh" to 2, "Zuhur" to 4, "Asar" to 4, "Magrib" to 3, "Isya" to 4,
        "Istikharah" to 2, "Hajat" to 2, "Taubat" to 2, "Tasbih" to 4)

    private lateinit var ring: RingView
    private lateinit var tvRakaat: TextView
    private lateinit var tvTarget: TextView
    private lateinit var tvDots: TextView
    private lateinit var tvMessage: TextView
    private lateinit var btnReset: TextView
    private var calibrationStatus: TextView? = null
    private val chips = mutableMapOf<Int, TextView>()

    private val gold = Color.parseColor("#F4C95D")
    private val dark = Color.parseColor("#062218")
    private val muted = Color.parseColor("#A8CFC0")

    private val finished: Boolean
        get() = sujud >= target * 2

    private val rakaatMsgs = listOf(
        "Satu rakaat selesai. Pelan-pelan, nikmati setiap gerakannya 🌿",
        "Dua rakaat. Hatimu makin hadir, lanjutkan ✨",
        "Tiga rakaat. Tinggal sedikit lagi 🤍"
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val prefs by lazy { getSharedPreferences("rakaat", MODE_PRIVATE) }

    private var bleRemote: BleRemote? = null

    /** 0 = 1 klik = 1 sujud, 1 = 1 klik = 1 rakaat (hanya untuk tombol fisik / cincin). */
    private val clickMode: Int get() = prefs.getInt("click_mode", 0)

    private val blePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.isNotEmpty() && result.values.all { it }) {
                startRingScan()
            } else {
                Toast.makeText(this, "Izin Bluetooth diperlukan untuk menghubungkan cincin", Toast.LENGTH_LONG).show()
            }
        }

    private fun blePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBlePermissions() = blePermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun ring(): BleRemote {
        bleRemote?.let { return it }
        val r = BleRemote(
            this,
            { onSujudTriggered(TriggerSource.BLE_REMOTE) },
            { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        )
        bleRemote = r
        return r
    }

    private fun showRingSettings() {
        val mode = clickMode
        val saved = prefs.getString("ble_address", null)
        val items = arrayOf(
            (if (mode == 0) "● " else "○ ") + "1 klik = 1 sujud",
            (if (mode == 1) "● " else "○ ") + "1 klik = 1 rakaat",
            if (saved == null) "Hubungkan cincin / perangkat BLE" else "Hubungkan ulang / ganti perangkat",
            "Putuskan & lupakan perangkat"
        )
        AlertDialog.Builder(this).setTitle("Cincin & Mode Klik")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> prefs.edit().putInt("click_mode", 0).apply()
                    1 -> prefs.edit().putInt("click_mode", 1).apply()
                    2 -> if (hasBlePermissions()) startRingScan() else blePermissionLauncher.launch(blePermissions())
                    3 -> {
                        bleRemote?.disconnect()
                        prefs.edit().remove("ble_address").apply()
                        Toast.makeText(this, "Perangkat dilupakan", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun startRingScan() {
        val r = ring()
        if (!r.isEnabled) {
            Toast.makeText(this, "Nyalakan Bluetooth dulu", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Mencari perangkat 8 detik… klik cincin agar terdeteksi", Toast.LENGTH_LONG).show()
        r.scan(8000L) { devices ->
            if (devices.isEmpty()) {
                Toast.makeText(this, "Tidak ada perangkat ditemukan", Toast.LENGTH_LONG).show()
            } else {
                val labels = devices.map { "${it.second}\n${it.first}" }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Pilih perangkat")
                    .setItems(labels) { _, which ->
                        val address = devices[which].first
                        prefs.edit().putString("ble_address", address).apply()
                        r.connect(address)
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        }
    }

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun dateOf(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    private fun prayerDone(name: String): Boolean {
        if (name !in farduPrayers || prefs.getString("prayer_date", "") != today()) return false
        return prefs.getBoolean("done_$name", false)
    }

    private fun checklistText(): String = farduPrayers.joinToString("   ") { name ->
        (if (prayerDone(name)) "✓ " else "○ ") + name
    }

    private fun showPrayerPicker() {
        val labels = prayers.map { name ->
            val kind = if (name in farduPrayers) "Fardu" else "Sunnah"
            "$name · $kind · ${prayerTargets[name]} rakaat" + if (prayerDone(name)) " ✓ selesai" else ""
        }.toTypedArray()
        var choice = prayers.indexOf(selectedPrayer).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Pilih sholat")
            .setSingleChoiceItems(labels, choice) { _, which -> choice = which }
            .setNegativeButton("Batal", null)
            .setPositiveButton("Bersiap") { _, _ -> beginPrayer(prayers[choice]) }
            .show()
    }

    private fun beginPrayer(name: String) {
        selectedPrayer = name
        target = prayerTargets[name] ?: 2
        sujud = 0
        prayerMode = true
        sessionStartMillis = 0L
        sessionStartElapsed = 0L
        sessionDurationMs = 0L
        sessionSaved = false
        showPreparationCountdown()
    }

    private fun cancelTimers() {
        timerRunnable?.let { handler.removeCallbacks(it) }
        timerRunnable = null
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
    }

    private fun showPreparationCountdown() {
        cancelTimers()
        val endAt = SystemClock.elapsedRealtime() + 10_000L
        fun labelFor(left: Long) =
            "$selectedPrayer\n\nBersiap untuk sholat\n\n${(left + 999L) / 1000L}"
        val label = text(labelFor(10_000L), 30f, Color.WHITE, true)
        val screen = FrameLayout(this).apply {
            setBackgroundColor(dark)
            addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        setContentView(screen)
        val tick = object : Runnable {
            override fun run() {
                val left = endAt - SystemClock.elapsedRealtime()
                if (left <= 0L) {
                    countdownRunnable = null
                    buildPrayerUi()
                    startStopwatch()
                    render(false)
                } else {
                    label.text = labelFor(left)
                    handler.postDelayed(this, 200L)
                }
            }
        }
        countdownRunnable = tick
        handler.postDelayed(tick, 200L)
    }

    private fun startStopwatch() {
        sessionStartMillis = System.currentTimeMillis()
        sessionStartElapsed = SystemClock.elapsedRealtime()
        sessionDurationMs = 0L
        sessionSaved = false
        val tick = object : Runnable {
            override fun run() {
                if (!sessionSaved) {
                    timerText?.text = "Durasi: ${durationText(SystemClock.elapsedRealtime() - sessionStartElapsed)}"
                    handler.postDelayed(this, 500L)
                }
            }
        }
        timerRunnable = tick
        handler.post(tick)
    }

    private fun finishPrayerSession() {
        if (sessionSaved || sessionStartElapsed == 0L) return
        sessionSaved = true
        timerRunnable?.let { handler.removeCallbacks(it) }
        timerRunnable = null
        // Durasi memakai jam monoton (tahan perubahan jam sistem); tanggal mengikuti waktu mulai.
        val duration = (SystemClock.elapsedRealtime() - sessionStartElapsed).coerceAtLeast(0L)
        sessionDurationMs = duration
        val records = try { JSONArray(prefs.getString("prayer_records", "[]")) } catch (_: Exception) { JSONArray() }
        records.put(JSONObject().apply {
            put("name", selectedPrayer)
            put("start", sessionStartMillis)
            put("end", sessionStartMillis + duration)
            put("dur", duration)
            put("date", dateOf(sessionStartMillis))
        })
        val edit = prefs.edit().putString("prayer_records", records.toString())
        if (selectedPrayer in farduPrayers) {
            val d = dateOf(sessionStartMillis)
            if (prefs.getString("prayer_date", "") != d) farduPrayers.forEach { edit.putBoolean("done_$it", false) }
            edit.putString("prayer_date", d).putBoolean("done_$selectedPrayer", true)
        }
        edit.apply()
        tvPrayerChecklist?.text = checklistText()
        timerText?.text = "Durasi: ${durationText(duration)}"
    }

    private fun durationText(ms: Long): String {
        val seconds = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    }

    private fun exitPrayer() {
        cancelTimers()
        prayerMode = false
        prayerCounter = null
        timerText = null
        hintText = null
        prayerActions = null
        sujud = 0
        sessionStartMillis = 0L
        sessionStartElapsed = 0L
        sessionSaved = false
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        buildUi()
        render(false)
    }

    private fun confirmCancel() {
        AlertDialog.Builder(this).setTitle("Batalkan sholat?")
            .setMessage("Sesi ini tidak akan dicatat di laporan.")
            .setNegativeButton("Lanjut", null)
            .setPositiveButton("Batalkan") { _, _ -> exitPrayer() }
            .show()
    }

    /** Satu pintu untuk semua pemicu (proximity, tombol fisik, BLE) dengan debounce konsisten. */
    private fun onSujudTriggered(source: TriggerSource): Boolean {
        val now = SystemClock.elapsedRealtime()
        val gap = if (source == TriggerSource.PROXIMITY) 800L else 300L
        if (finished || now - lastCountTime <= gap) return false
        if (prayerMode && (sessionStartElapsed == 0L || sessionSaved)) return false
        lastCountTime = now
        val rakaatStep = source != TriggerSource.PROXIMITY && source != TriggerSource.MANUAL && clickMode == 1
        sujud = if (rakaatStep) minOf(target * 2, (sujud / 2 + 1) * 2) else sujud + 1
        if (finished) buzzFinish() else if (sujud % 2 == 0) buzz(120) else buzz(40)
        render(true)
        return true
    }

    private fun onSujudCorrection(source: TriggerSource = TriggerSource.MANUAL): Boolean {
        if (sujud <= 0 || (prayerMode && (sessionSaved || sessionStartElapsed == 0L))) return false
        val rakaatStep = source != TriggerSource.MANUAL && clickMode == 1
        sujud = if (rakaatStep) maxOf(0, ((sujud - 1) / 2) * 2) else sujud - 1
        render(true)
        return true
    }

    private fun showPrayerCalendar() {
        val cal = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            val date = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
            val records = try { JSONArray(prefs.getString("prayer_records", "[]")) } catch (_: Exception) { JSONArray() }
            val timeFmt = SimpleDateFormat("HH:mm", Locale("id", "ID"))
            val rows = mutableListOf<Pair<Long, String>>()
            for (i in 0 until records.length()) {
                val item = records.optJSONObject(i) ?: continue
                if (item.optString("date") == date) {
                    val start = item.optLong("start")
                    val end = item.optLong("end")
                    val dur = if (item.has("dur")) item.optLong("dur") else end - start
                    rows.add(start to "${item.optString("name")}  ·  ${timeFmt.format(Date(start))}–${timeFmt.format(Date(end))}  ·  ${durationText(dur)}")
                }
            }
            val message = if (rows.isEmpty()) "Belum ada catatan sholat pada tanggal ini."
                else rows.sortedBy { it.first }.joinToString("\n\n") { it.second }
            AlertDialog.Builder(this).setTitle(String.format(Locale.US, "Laporan sholat · %02d/%02d/%04d", day, month + 1, year))
                .setMessage(message).setPositiveButton("Tutup", null).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.also { it.screenBrightness = 0.25f }

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    !prayerMode -> finish()
                    countdownRunnable != null || sessionSaved -> exitPrayer()
                    else -> confirmCancel()
                }
            }
        })

        buildUi()
        render(false)

        val savedRing = prefs.getString("ble_address", null)
        if (savedRing != null && hasBlePermissions() && ring().isEnabled) ring().connect(savedRing)

        if (proximity == null) {
            Toast.makeText(this, "HP ini tidak punya sensor proximity", Toast.LENGTH_LONG).show()
        }
    }

    private fun roundBg(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun pill(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(10), dp(18), dp(10))
        setOnClickListener { onClick() }
    }

    private fun stylePill(tv: TextView, selected: Boolean) {
        if (selected) {
            tv.background = roundBg(gold, 22)
            tv.setTextColor(dark)
        } else {
            tv.background = roundBg(Color.parseColor("#1F5A46"), 22)
            tv.setTextColor(Color.WHITE)
        }
    }

    private fun lp(w: Int, h: Int, top: Int = 0, side: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { setMargins(dp(side), dp(top), dp(side), 0) }

    private fun buildUi() {
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            buildLandscapeUi()
            return
        }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(32), dp(20), dp(24))
        }

        root.addView(text("بِسْمِ اللَّهِ", 30f, gold), lp(wrap, wrap))
        root.addView(text("Pilih jumlah rakaat", 14f, muted), lp(wrap, wrap, 12))

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (n in listOf(2, 3, 4)) {
            val chip = pill("$n rakaat") {
                target = n
                sujud = 0
                render(true)
            }
            chips[n] = chip
            chipRow.addView(chip, lp(wrap, wrap, 0, 6))
        }
        root.addView(chipRow, lp(wrap, wrap, 10))

        val frame = FrameLayout(this)
        ring = RingView(this, dp(14).toFloat())
        frame.addView(ring, FrameLayout.LayoutParams(match, match))

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        tvRakaat = text("0", 88f, Color.WHITE, true)
        tvTarget = text("", 15f, muted)
        center.addView(tvRakaat, lp(wrap, wrap))
        center.addView(tvTarget, lp(wrap, wrap))
        frame.addView(center, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
        root.addView(frame, lp(dp(280), dp(280), 24))

        tvDots = text("○  ○", 30f, gold)
        root.addView(tvDots, lp(wrap, wrap, 16))

        tvMessage = text("", 17f, Color.WHITE)
        tvMessage.minLines = 3
        root.addView(tvMessage, lp(match, wrap, 8, 12))

        tvPrayerChecklist = text(checklistText(), 13f, muted)
        root.addView(tvPrayerChecklist!!, lp(match, wrap, 8, 4))

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnUndo = pill("-1 Sujud") { onSujudCorrection() }
        stylePill(btnUndo, false)
        btnReset = pill("Reset") {
            sujud = 0
            render(true)
        }
        stylePill(btnReset, false)
        btnRow.addView(btnUndo, lp(wrap, wrap, 0, 6))
        btnRow.addView(btnReset, lp(wrap, wrap, 0, 6))
        root.addView(btnRow, lp(wrap, wrap, 20))

        val btnCalibration = pill("Tes Sensor") { showCalibration() }
        stylePill(btnCalibration, true)
        root.addView(btnCalibration, lp(wrap, wrap, 12))

        val cameraExperiment = pill("Eksperimen Kamera Depan") { openCameraExperiment() }
        stylePill(cameraExperiment, false)
        root.addView(cameraExperiment, lp(wrap, wrap, 10))

        val btnStartPrayer = pill("Pilih Sholat & Mulai") { showPrayerPicker() }
        stylePill(btnStartPrayer, true)
        root.addView(btnStartPrayer, lp(wrap, wrap, 12))
        val calendarButton = pill("Kalender & Laporan") { showPrayerCalendar() }
        stylePill(calendarButton, false)
        root.addView(calendarButton, lp(wrap, wrap, 10))
        val ringButton = pill("Cincin & Mode Klik") { showRingSettings() }
        stylePill(ringButton, false)
        root.addView(ringButton, lp(wrap, wrap, 10))

        root.addView(
            text(
                "Taruh HP di sebelah kiri tempat dahi saat sujud, layar menghadap atas.",
                12f,
                muted
            ),
            lp(match, wrap, 20, 16)
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0B3D2E"), Color.parseColor("#062218"))
            )
            addView(root, ViewGroup.LayoutParams(match, match))
        }
        setContentView(scroll)
    }


    private fun buildLandscapeUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#0B3D2E"), Color.parseColor("#062218"))
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            setBackground(background)
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(8), 0)
        }
        root.addView(left, LinearLayout.LayoutParams(0, match, 5f))
        root.addView(right, LinearLayout.LayoutParams(0, match, 6f))

        left.addView(text("بِسْمِ اللَّهِ", 24f, gold), lp(wrap, wrap))
        left.addView(text("Pilih jumlah rakaat", 13f, muted), lp(wrap, wrap, 2))
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (n in listOf(2, 3, 4)) {
            val chip = pill("$n rakaat") {
                target = n
                sujud = 0
                render(true)
            }
            chips[n] = chip
            chipRow.addView(chip, lp(wrap, wrap, 0, 4))
        }
        left.addView(chipRow, lp(wrap, wrap, 6))

        val frame = FrameLayout(this)
        ring = RingView(this, dp(10).toFloat())
        frame.addView(ring, FrameLayout.LayoutParams(match, match))
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        tvRakaat = text("0", 64f, Color.WHITE, true)
        tvTarget = text("", 13f, muted)
        center.addView(tvRakaat, lp(wrap, wrap))
        center.addView(tvTarget, lp(wrap, wrap))
        frame.addView(center, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
        left.addView(frame, lp(dp(190), dp(190), 4))

        tvDots = text("○  ○", 24f, gold)
        right.addView(tvDots, lp(wrap, wrap))
        tvMessage = text("", 15f, Color.WHITE)
        tvMessage.minLines = 2
        right.addView(tvMessage, lp(match, wrap, 2, 8))
        tvPrayerChecklist = text(checklistText(), 12f, muted)
        right.addView(tvPrayerChecklist!!, lp(match, wrap, 5, 4))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val undo = pill("-1 Sujud") { onSujudCorrection() }
        stylePill(undo, false)
        btnReset = pill("Reset") {
            sujud = 0
            render(true)
        }
        stylePill(btnReset, false)
        controls.addView(undo, lp(wrap, wrap, 0, 4))
        controls.addView(btnReset, lp(wrap, wrap, 0, 4))
        right.addView(controls, lp(wrap, wrap, 6))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val calibrate = pill("Tes Sensor") { showCalibration() }
        stylePill(calibrate, true)
        val cameraExperiment = pill("Tes Kamera") { openCameraExperiment() }
        stylePill(cameraExperiment, false)
        val start = pill("Pilih Sholat") { showPrayerPicker() }
        stylePill(start, true)
        actions.addView(cameraExperiment, lp(wrap, wrap, 0, 4))
        actions.addView(calibrate, lp(wrap, wrap, 0, 4))
        actions.addView(start, lp(wrap, wrap, 0, 4))
        right.addView(actions, lp(wrap, wrap, 8))
        val calendarButton = pill("Kalender & Laporan") { showPrayerCalendar() }
        stylePill(calendarButton, false)
        right.addView(calendarButton, lp(wrap, wrap, 5))
        val ringButton = pill("Cincin & Mode Klik") { showRingSettings() }
        stylePill(ringButton, false)
        right.addView(ringButton, lp(wrap, wrap, 5))
        right.addView(
            text("Letakkan HP di samping kiri area dahi, layar menghadap atas.", 11f, muted),
            lp(match, wrap, 5, 8)
        )
        setContentView(root)
    }

    private fun buildPrayerUi() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val counter = text("0 / $target", if (landscape) 64f else 88f, Color.WHITE, true)
        val timer = text("Durasi: 00:00:00", if (landscape) 20f else 24f, gold, true)
        val hint = text("Selesaikan sholat dengan tenang", 14f, muted)
        prayerCounter = counter
        timerText = timer
        hintText = hint
        val elapsed = when {
            sessionSaved -> sessionDurationMs
            sessionStartElapsed > 0L -> SystemClock.elapsedRealtime() - sessionStartElapsed
            else -> 0L
        }
        timer.text = "Durasi: ${durationText(elapsed)}"

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val undo = pill("-1 Sujud") { onSujudCorrection() }
        stylePill(undo, false)
        val cancel = pill("Batal") { if (!sessionSaved) confirmCancel() }
        stylePill(cancel, false)
        actions.addView(undo, lp(wrap, wrap, 0, 6))
        actions.addView(cancel, lp(wrap, wrap, 0, 6))
        prayerActions = actions

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            addView(text(selectedPrayer, 22f, muted), lp(match, wrap))
            addView(counter, lp(match, wrap, 8))
            addView(timer, lp(match, wrap, 8))
            addView(hint, lp(match, wrap, 12))
            addView(actions, lp(wrap, wrap, 16))
            setOnClickListener { if (finished && sessionSaved) exitPrayer() }
        }
        val screen = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(dark)
            addView(content, ViewGroup.LayoutParams(match, match))
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        setContentView(screen)
    }

    private fun openCameraExperiment() {
        startActivity(android.content.Intent(this, CameraExperimentActivity::class.java))
    }

    private fun showCalibration() {
        val info = text("Dekatkan telapak tangan perlahan ke bagian atas layar, tepat di area sensor. Jangan menekan layar.", 16f, Color.WHITE)
        info.gravity = Gravity.CENTER
        info.setPadding(dp(20), dp(20), dp(20), dp(20))
        calibrationStatus = info
        val dialog = AlertDialog.Builder(this)
            .setTitle("Kalibrasi Sensor Proximity")
            .setView(info)
            .setPositiveButton("Selesai", null)
            .create()
        dialog.setOnDismissListener { calibrationStatus = null }
        dialog.show()
        updateCalibrationStatus(null)
    }

    private fun updateCalibrationStatus(value: Float?) {
        val maxRange = proximity?.maximumRange ?: 0f
        val status = if (value == null) "Belum menerima data sensor" else if (value < maxRange) "TERDETEKSI DEKAT" else "TERDETEKSI JAUH"
        calibrationStatus?.text = "Dekatkan tangan ke area sensor di bagian atas layar. Jauhkan dan dekatkan beberapa kali.\n\n$status\nNilai: ${value?.toString() ?: "—"}\nJangkauan maksimum: $maxRange\n\nJika status berubah, sensor merespons."
    }

    private fun messageFor(): String {
        if (finished) return "Alhamdulillah, sholat selesai!\nSemoga diterima 🤲"
        if (sujud == 0) return "Bismillah. Tenangkan hati,\nmulai sholatmu 🌙"
        if (sujud % 2 == 1) return "Sujud adalah saat paling dekat dengan Allah.\nPerbanyak doa 🤍"
        val r = sujud / 2
        return rakaatMsgs[(r - 1) % rakaatMsgs.size] + "\nSisa ${target - r} rakaat"
    }

    private fun render(animate: Boolean) {
        if (prayerMode) {
            prayerCounter?.text = "${(sujud / 2).coerceAtMost(target)} / $target"
            if (finished) {
                finishPrayerSession()
                hintText?.text = "Alhamdulillah, sholat selesai 🤲\nKetuk layar untuk kembali"
                prayerActions?.visibility = View.GONE
            }
            return
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        for ((n, chip) in chips) stylePill(chip, n == target)

        tvRakaat.text = (sujud / 2).toString()
        tvTarget.text = "dari $target rakaat"
        tvDots.text = when {
            sujud == 0 -> "○  ○"
            sujud % 2 == 1 -> "●  ○"
            else -> "●  ●"
        }
        tvMessage.text = messageFor()
        tvPrayerChecklist?.text = checklistText()
        btnReset.text = if (finished) "Mulai lagi" else "Reset"

        val to = (sujud.toFloat() / (target * 2)).coerceIn(0f, 1f)
        if (animate) {
            ValueAnimator.ofFloat(ring.progress, to).apply {
                duration = 400
                addUpdateListener { ring.progress = it.animatedValue as Float }
                start()
            }
        } else {
            ring.progress = to
        }
    }

    private fun buzz(ms: Long) {
        vibrator?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun buzzFinish() {
        vibrator?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120, 80, 350), -1)
        )
    }

    override fun onResume() {
        super.onResume()
        awaitingBaseline = true // abaikan pembacaan pertama agar tidak ada hitungan palsu setelah resume
        proximity?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        when {
            countdownRunnable != null -> Unit
            prayerMode -> { buildPrayerUi(); render(false) }
            else -> { buildUi(); render(false) }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (prayerMode) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_ENTER -> {
                    if (event.repeatCount == 0) onSujudTriggered(TriggerSource.KEY_EVENT)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.repeatCount == 0) onSujudCorrection(TriggerSource.KEY_EVENT)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val maxRange = proximity?.maximumRange ?: 5f
        val sensorValue = event.values[0]
        updateCalibrationStatus(sensorValue)
        val near = sensorValue < maxRange
        if (awaitingBaseline) {
            awaitingBaseline = false
            isNear = near
            return
        }
        // 1 sujud = status berubah dari jauh -> dekat
        if (near && !isNear) onSujudTriggered(TriggerSource.PROXIMITY)
        isNear = near
    }

    override fun onDestroy() {
        cancelTimers()
        bleRemote?.disconnect()
        super.onDestroy()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
