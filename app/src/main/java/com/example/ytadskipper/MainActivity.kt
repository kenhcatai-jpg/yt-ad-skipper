package com.example.ytadskipper

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceStatus: TextView
    private lateinit var tvSkippedCount: TextView
    private lateinit var switchAutoSkip: SwitchCompat
    private lateinit var switchAutoMute: SwitchCompat

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_SKIPPED_COUNT) {
            runOnUiThread { updateSkippedCount() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvSkippedCount = findViewById(R.id.tvSkippedCount)
        switchAutoSkip = findViewById(R.id.switchAutoSkip)
        switchAutoMute = findViewById(R.id.switchAutoMute)

        switchAutoSkip.isChecked = Prefs.isAutoSkipEnabled(this)
        switchAutoMute.isChecked = Prefs.isAutoMuteEnabled(this)

        switchAutoSkip.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoSkipEnabled(this, isChecked)
        }

        switchAutoMute.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoMuteEnabled(this, isChecked)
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
    }

    override fun onResume() {
        super.onResume()
        Prefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        updateSkippedCount()
        updateServiceStatus()
    }

    override fun onPause() {
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    private fun updateSkippedCount() {
        val count = Prefs.getSkippedCount(this)
        tvSkippedCount.text = "Tổng số quảng cáo đã bỏ qua: $count"
    }

    private fun updateServiceStatus() {
        val enabled = isAccessibilityServiceEnabled()
        tvServiceStatus.text = if (enabled) {
            "Trạng thái Hỗ trợ tiếp cận: ĐANG BẬT"
        } else {
            "Trạng thái Hỗ trợ tiếp cận: CHƯA BẬT"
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
