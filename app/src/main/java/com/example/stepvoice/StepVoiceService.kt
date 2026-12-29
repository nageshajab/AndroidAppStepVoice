package com.example.stepvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StepVoiceService : Service(), SensorEventListener, TextToSpeech.OnInitListener {

    private lateinit var sensorManager: SensorManager
    private var stepSensor: Sensor? = null
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private var announceInterval = 500
    private var lastAnnouncedTodaySteps = 0
    private var todaySteps = 0

    companion object {
        const val CHANNEL_ID = "step_voice_channel"
        const val NOTIFICATION_ID = 101
        const val EXTRA_INTERVAL = "extra_interval"

        const val ACTION_STEP_UPDATE = "com.example.stepvoice.ACTION_STEP_UPDATE"
        const val EXTRA_TODAY_STEPS = "extra_today_steps"

        private const val PREFS_NAME = "step_voice_prefs"
        private const val KEY_DATE = "day_date"
        private const val KEY_DAY_BASELINE = "day_baseline_steps"
        private const val KEY_LAST_SENSOR_TOTAL = "last_sensor_total"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(this, this)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        stepSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        announceInterval = intent?.getIntExtra(EXTRA_INTERVAL, 500)?.coerceAtLeast(1) ?: 500
        todaySteps = getCachedTodaySteps()
        lastAnnouncedTodaySteps = (todaySteps / announceInterval) * announceInterval

        val notification = buildNotification("Today: $todaySteps steps (every $announceInterval)")
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)

        broadcastTodaySteps(todaySteps)

        stepSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }

        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            ttsReady = true
            speak("Walk started. I will announce every $announceInterval steps.")
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_STEP_COUNTER) return

        val totalSinceBoot = event.values[0].toInt()
        todaySteps = computeAndSaveTodaySteps(totalSinceBoot)

        updateNotification("Today: $todaySteps steps (every $announceInterval)")
        broadcastTodaySteps(todaySteps)

        if (todaySteps - lastAnnouncedTodaySteps >= announceInterval) {
            lastAnnouncedTodaySteps = (todaySteps / announceInterval) * announceInterval
            speak("$lastAnnouncedTodaySteps steps completed")
        }
    }

    private fun todayKey(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun getCachedTodaySteps(): Int {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val savedDate = prefs.getString(KEY_DATE, null)
        val currentDate = todayKey()
        if (savedDate != currentDate) {
            prefs.edit()
                .putString(KEY_DATE, currentDate)
                .remove(KEY_DAY_BASELINE)
                .putInt(KEY_LAST_SENSOR_TOTAL, 0)
                .apply()
            return 0
        }
        val baseline = prefs.getInt(KEY_DAY_BASELINE, -1)
        val lastTotal = prefs.getInt(KEY_LAST_SENSOR_TOTAL, -1)
        return if (baseline >= 0 && lastTotal >= baseline) lastTotal - baseline else 0
    }

    private fun computeAndSaveTodaySteps(totalSinceBoot: Int): Int {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val currentDate = todayKey()
        val savedDate = prefs.getString(KEY_DATE, null)

        var baseline = prefs.getInt(KEY_DAY_BASELINE, -1)
        val prevTotal = prefs.getInt(KEY_LAST_SENSOR_TOTAL, -1)

        // New day OR phone rebooted (counter dropped below previous total)
        if (savedDate != currentDate || baseline < 0 || (prevTotal >= 0 && totalSinceBoot < prevTotal)) {
            baseline = totalSinceBoot
            lastAnnouncedTodaySteps = 0
        }

        prefs.edit()
            .putString(KEY_DATE, currentDate)
            .putInt(KEY_DAY_BASELINE, baseline)
            .putInt(KEY_LAST_SENSOR_TOTAL, totalSinceBoot)
            .apply()

        return (totalSinceBoot - baseline).coerceAtLeast(0)
    }

    private fun broadcastTodaySteps(steps: Int) {
        val updateIntent = Intent(ACTION_STEP_UPDATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_TODAY_STEPS, steps)
        }
        sendBroadcast(updateIntent)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed for step counter
    }

    private fun speak(text: String) {
        if (ttsReady) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "step_alert")
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Step Voice Tracking",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("StepVoice Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        sensorManager.unregisterListener(this)
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}