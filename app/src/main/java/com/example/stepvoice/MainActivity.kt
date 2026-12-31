package com.example.stepvoice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.switchmaterial.SwitchMaterial
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var pageHome: LinearLayout
    private lateinit var pageSettings: LinearLayout
    private lateinit var btnMenuHome: Button
    private lateinit var btnMenuSettings: Button
    private lateinit var tvTodaySteps: TextView
    private lateinit var etInterval: EditText
    private lateinit var switchNotifications: SwitchMaterial
    private lateinit var switchHourlyReminder: SwitchMaterial
    private var receiverRegistered = false

    private val stepReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == StepVoiceService.ACTION_STEP_UPDATE) {
                val steps = intent.getIntExtra(StepVoiceService.EXTRA_TODAY_STEPS, 0)
                tvTodaySteps.text = steps.toString()
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val activityGranted = results[Manifest.permission.ACTIVITY_RECOGNITION] ?: hasActivityPermission()
        if (activityGranted) {
            if (isNotificationsEnabled()) {
                startStepService(getSavedInterval())
            }
        } else {
            Toast.makeText(this, "Physical activity permission is required.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val bottomMenuBar = findViewById<LinearLayout>(R.id.bottomMenuBar)
        val baseBottomPadding = bottomMenuBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(bottomMenuBar) { view, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.setPadding(
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                baseBottomPadding + navBars.bottom
            )
            insets
        }

        pageHome = findViewById(R.id.pageHome)
        pageSettings = findViewById(R.id.pageSettings)
        btnMenuHome = findViewById(R.id.btnMenuHome)
        btnMenuSettings = findViewById(R.id.btnMenuSettings)
        tvTodaySteps = findViewById(R.id.tvTodaySteps)
        etInterval = findViewById(R.id.etInterval)
        switchNotifications = findViewById(R.id.switchNotifications)
        switchHourlyReminder = findViewById(R.id.switchHourlyReminder)
        switchHourlyReminder.isChecked = isHourlyReminderEnabled()
        switchHourlyReminder.isEnabled = isNotificationsEnabled()

        // Load saved preferences into Settings UI
        etInterval.setText(getSavedInterval().toString())
        switchNotifications.isChecked = isNotificationsEnabled()

        // Menu navigation
        btnMenuHome.setOnClickListener { showHomePage() }
        btnMenuSettings.setOnClickListener { showSettingsPage() }

        // Save interval in Settings
        findViewById<Button>(R.id.btnSaveInterval).setOnClickListener {
            val newInterval = etInterval.text.toString().toIntOrNull()
            if (newInterval == null || newInterval < 1) {
                Toast.makeText(this, "Enter a number greater than 0", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveInterval(newInterval)
            if (isNotificationsEnabled()) {
                startStepService(newInterval)
            }
            Toast.makeText(this, "Saved: announce every $newInterval steps", Toast.LENGTH_SHORT).show()
        }

// Update switchNotifications listener:
        switchNotifications.setOnCheckedChangeListener { _, isChecked ->
            saveNotificationsEnabled(isChecked)
            switchHourlyReminder.isEnabled = isChecked
            if (isChecked) {
                requestPermissionsAndStart()
            } else {
                stopService(Intent(this, StepVoiceService::class.java))
                Toast.makeText(this, "All notifications turned off", Toast.LENGTH_SHORT).show()
            }
        }

        // Add switchHourlyReminder listener:
        switchHourlyReminder.setOnCheckedChangeListener { _, isChecked ->
            saveHourlyReminderEnabled(isChecked)
            if (isNotificationsEnabled()) {
                startStepService(getSavedInterval())
            }
            val msg = if (isChecked) "Hourly reminder enabled" else "Hourly reminder disabled"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        showHomePage()
        tvTodaySteps.text = readCachedTodaySteps().toString()

        // Automatically start counting & notifying on app launch if enabled
        if (isNotificationsEnabled()) {
            requestPermissionsAndStart()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showHomePage()
        tvTodaySteps.text = readCachedTodaySteps().toString()
    }

    override fun onStart() {
        super.onStart()
        tvTodaySteps.text = readCachedTodaySteps().toString()
        if (!receiverRegistered) {
            val filter = IntentFilter(StepVoiceService.ACTION_STEP_UPDATE)
            ContextCompat.registerReceiver(
                this,
                stepReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(stepReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun showHomePage() {
        pageHome.visibility = View.VISIBLE
        pageSettings.visibility = View.GONE
        btnMenuHome.setTextColor(Color.parseColor("#1976D2"))
        btnMenuSettings.setTextColor(Color.parseColor("#666666"))
    }

    private fun showSettingsPage() {
        pageHome.visibility = View.GONE
        pageSettings.visibility = View.VISIBLE
        btnMenuHome.setTextColor(Color.parseColor("#666666"))
        btnMenuSettings.setTextColor(Color.parseColor("#1976D2"))
    }

    private fun hasActivityPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACTIVITY_RECOGNITION
                ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasActivityPermission()) {
            needed.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startStepService(getSavedInterval())
        }
    }

    // Update startStepService(interval: Int) to pass both flags:
    private fun startStepService(interval: Int) {
        val serviceIntent = Intent(this, StepVoiceService::class.java).apply {
            putExtra(StepVoiceService.EXTRA_INTERVAL, interval)
            putExtra(StepVoiceService.EXTRA_HOURLY_ENABLED, isHourlyReminderEnabled())
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }
    // Add preference helpers:
    private fun isHourlyReminderEnabled(): Boolean {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getBoolean(KEY_HOURLY_REMINDER_ENABLED, true)
    }
    private fun saveHourlyReminderEnabled(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HOURLY_REMINDER_ENABLED, enabled)
            .apply()
    }


    private fun readCachedTodaySteps(): Int {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val savedDate = prefs.getString(KEY_DATE, null)
        if (savedDate != todayKey) return 0

        val baseline = prefs.getInt(KEY_DAY_BASELINE, -1)
        val lastTotal = prefs.getInt(KEY_LAST_SENSOR_TOTAL, -1)
        return if (baseline >= 0 && lastTotal >= baseline) lastTotal - baseline else 0
    }

    private fun getSavedInterval(): Int {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getInt(KEY_INTERVAL, 500)
            .coerceAtLeast(1)
    }

    private fun saveInterval(interval: Int) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putInt(KEY_INTERVAL, interval)
            .apply()
    }

    private fun isNotificationsEnabled(): Boolean {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
    }

    private fun saveNotificationsEnabled(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "step_voice_prefs"
        private const val KEY_DATE = "day_date"
        private const val KEY_DAY_BASELINE = "day_baseline_steps"
        private const val KEY_LAST_SENSOR_TOTAL = "last_sensor_total"
        private const val KEY_INTERVAL = "announce_interval"
        private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        // Add to companion object:
        private const val KEY_HOURLY_REMINDER_ENABLED = "hourly_reminder_enabled"
    }
}