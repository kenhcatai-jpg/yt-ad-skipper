package com.example.ytadskipper

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceStatus: TextView
    private lateinit var tvSkippedCount: TextView
    private lateinit var tvSleepStatus: TextView
    private lateinit var tvHealthStatus: TextView
    private lateinit var tvLastYtEvent: TextView
    private lateinit var tvDebugLogs: TextView
    private lateinit var switchAutoSkip: SwitchCompat
    private lateinit var switchAutoMute: SwitchCompat
    private lateinit var switchAutoNext: SwitchCompat
    private lateinit var etCustomMinutes: EditText

    private val uiHandler = Handler(Looper.getMainLooper())
    private val countdownRunnable = object : Runnable {
        override fun run() {
            updateServiceStatus()
            updateSleepStatus()
            updateDebugSection()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_SKIPPED_COUNT -> runOnUiThread { updateSkippedCount() }
            Prefs.KEY_SLEEP_END_TIME -> runOnUiThread { updateSleepStatus() }
            Prefs.KEY_LAST_YT_EVENT_TIME, Prefs.KEY_DEBUG_LOGS -> runOnUiThread { updateDebugSection() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvSkippedCount = findViewById(R.id.tvSkippedCount)
        tvSleepStatus = findViewById(R.id.tvSleepStatus)
        tvHealthStatus = findViewById(R.id.tvHealthStatus)
        tvLastYtEvent = findViewById(R.id.tvLastYtEvent)
        tvDebugLogs = findViewById(R.id.tvDebugLogs)
        switchAutoSkip = findViewById(R.id.switchAutoSkip)
        switchAutoMute = findViewById(R.id.switchAutoMute)
        switchAutoNext = findViewById(R.id.switchAutoNext)
        etCustomMinutes = findViewById(R.id.etCustomMinutes)

        switchAutoSkip.isChecked = Prefs.isAutoSkipEnabled(this)
        switchAutoMute.isChecked = Prefs.isAutoMuteEnabled(this)
        switchAutoNext.isChecked = Prefs.isAutoNextEnabled(this)

        switchAutoSkip.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoSkipEnabled(this, isChecked)
        }

        switchAutoMute.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoMuteEnabled(this, isChecked)
        }

        switchAutoNext.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoNextEnabled(this, isChecked)
        }

        findViewById<Button>(R.id.btnSleep30).setOnClickListener { startSleepTimer(30) }
        findViewById<Button>(R.id.btnSleep60).setOnClickListener { startSleepTimer(60) }
        findViewById<Button>(R.id.btnSleep120).setOnClickListener { startSleepTimer(120) }

        findViewById<Button>(R.id.btnStartSleep).setOnClickListener {
            val raw = etCustomMinutes.text?.toString()?.trim().orEmpty()
            val minutes = raw.toIntOrNull()
            if (minutes == null || minutes <= 0) {
                Toast.makeText(this, "Vui lòng nhập số phút hợp lệ (> 0)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startSleepTimer(minutes)
        }

        findViewById<Button>(R.id.btnCancelSleep).setOnClickListener {
            SleepTimerManager.cancelTimer(this)
            updateSleepStatus()
            Toast.makeText(this, "Đã hủy hẹn giờ ngủ", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnOpenAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnOpenAppDetails).setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            Prefs.clearDebugLogs(this)
            updateDebugSection()
        }
    }

    private fun startSleepTimer(minutes: Int) {
        SleepTimerManager.startTimer(this, minutes)
        updateSleepStatus()
        Toast.makeText(this, "Đã hẹn giờ ngủ sau $minutes phút", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        Prefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        updateSkippedCount()
        updateServiceStatus()
        updateDebugSection()
        uiHandler.removeCallbacks(countdownRunnable)
        uiHandler.post(countdownRunnable)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(countdownRunnable)
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    private fun updateSkippedCount() {
        val count = Prefs.getSkippedCount(this)
        tvSkippedCount.text = "Tổng số quảng cáo đã bỏ qua: $count"
    }

    private fun updateSleepStatus() {
        val endTime = Prefs.getSleepEndTime(this)
        val remainingMs = endTime - System.currentTimeMillis()
        if (endTime <= 0L || remainingMs <= 0L) {
            tvSleepStatus.text = "Hẹn giờ ngủ: Chưa bật"
            return
        }
        val totalSeconds = remainingMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        tvSleepStatus.text = String.format(
            Locale.getDefault(),
            "Hẹn giờ ngủ còn: %02d:%02d:%02d",
            hours,
            minutes,
            seconds
        )
    }

    private fun updateDebugSection() {
        val lastYt = Prefs.getLastYtEventTime(this)
        if (lastYt <= 0L) {
            tvLastYtEvent.text = "Sự kiện YouTube gần nhất: Chưa nhận được"
        } else {
            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastYt))
            val agoSec = ((System.currentTimeMillis() - lastYt) / 1000L).coerceAtLeast(0L)
            tvLastYtEvent.text = "Sự kiện YouTube gần nhất: $timeStr (${agoSec}s trước)"
        }
        val logs = Prefs.getDebugLogs(this)
        tvDebugLogs.text = if (logs.isBlank()) "(Chưa có log)" else logs

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOk = pm?.isIgnoringBatteryOptimizations(packageName) == true
        val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val exactAlarmOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am?.canScheduleExactAlarms() == true
        } else {
            true
        }
        val batteryLabel = if (batteryOk) "Không hạn chế ✓" else "Đang hạn chế ⚠"
        val alarmLabel = if (exactAlarmOk) "Exact Alarm ✓" else "Dự phòng"
        val engineMode = YouTubeAdSkipperService.currentModeLabel
        tvHealthStatus.text = "Pin: $batteryLabel  |  Hẹn giờ: $alarmLabel\nEngine: $engineMode"
    }

    private fun updateServiceStatus() {
        val enabled = isAccessibilityServiceEnabled()
        val running = YouTubeAdSkipperService.isRunning
        tvServiceStatus.text = when {
            enabled && running -> "Trạng thái Hỗ trợ tiếp cận: ĐANG BẬT (Đang hoạt động)"
            enabled && !running -> "Trạng thái Hỗ trợ tiếp cận: ĐÃ BẬT nhưng BỊ HỆ THỐNG NGẮT (hãy tắt bật lại)"
            else -> "Trạng thái Hỗ trợ tiếp cận: CHƯA BẬT"
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, YouTubeAdSkipperService::class.java).flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}
