package com.example.stepvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import android.os.Handler
import android.os.Looper
import java.util.Calendar
class StepVoiceService : Service(), SensorEventListener, TextToSpeech.OnInitListener {

    private lateinit var sensorManager: SensorManager
    private var stepSensor: Sensor? = null
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val activeUtterances = AtomicInteger(0)

    private var announceInterval = 500
    private var lastAnnouncedTodaySteps = 0
    private var todaySteps = 0
    private val hourlyHandler = Handler(Looper.getMainLooper())
    private var hourlyReminderEnabled = true
    private var lastAnnouncedHour = -1
    private val marathiLocale = Locale("mr", "IN")


    private val hourlyCheckRunnable = object : Runnable {
        override fun run() {
            if (hourlyReminderEnabled) {
                checkAndAnnounceHour()
            }
            scheduleNextHourCheck()
        }
    }
    companion object {
        const val CHANNEL_ID = "step_voice_channel_v2"
        const val NOTIFICATION_ID = 101
        const val EXTRA_INTERVAL = "extra_interval"
        const val EXTRA_HOURLY_ENABLED = "extra_hourly_enabled"

        const val ACTION_STEP_UPDATE = "com.example.stepvoice.ACTION_STEP_UPDATE"
        const val EXTRA_TODAY_STEPS = "extra_today_steps"

        private const val PREFS_NAME = "step_voice_prefs"
        private const val KEY_DATE = "day_date"
        private const val KEY_DAY_BASELINE = "day_baseline_steps"
        private const val KEY_LAST_SENSOR_TOTAL = "last_sensor_total"
        private const val KEY_HOURLY_REMINDER_ENABLED = "hourly_reminder_enabled"
        private const val KEY_IS_RUNNING = "is_running"
    }
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "StepVoice:TtsWakeLock"
        ).apply {
            setReferenceCounted(false)
        }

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
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        hourlyReminderEnabled = intent?.getBooleanExtra(
            EXTRA_HOURLY_ENABLED,
            prefs.getBoolean(KEY_HOURLY_REMINDER_ENABLED, true)
        ) ?: prefs.getBoolean(KEY_HOURLY_REMINDER_ENABLED, true)

        hourlyHandler.removeCallbacks(hourlyCheckRunnable)
        if (hourlyReminderEnabled) {
            scheduleNextHourCheck()
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            tts.setAudioAttributes(attrs)

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    releaseAudioAndWakeLockIfIdle()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    releaseAudioAndWakeLockIfIdle()
                }
            })

            ttsReady = true

            // Launch confirmation in English (keeps your existing startup cue)
            tts.language = Locale.US
            speak("Walk started. I will announce every $announceInterval steps.")

            // Temporary launch test: speak current hour in Marathi right away (remove after testing)
            if (hourlyReminderEnabled) {
                val cal = Calendar.getInstance()
                val hour24 = cal.get(Calendar.HOUR_OF_DAY)
                val hour12 = when {
                    hour24 == 0 -> 12
                    hour24 > 12 -> hour24 - 12
                    else -> hour24
                }
                speakInLanguage(
                    marathiHourText(hour24, hour12),
                    marathiLocale,
                    "It's $hour12 o'clock"
                )
            }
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
    private fun scheduleNextHourCheck() {
        val now = Calendar.getInstance()
        val next = Calendar.getInstance().apply {
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.HOUR_OF_DAY, 1)
        }
        val delayMs = (next.timeInMillis - now.timeInMillis).coerceAtLeast(1_000L)
        hourlyHandler.postDelayed(hourlyCheckRunnable, delayMs)
    }

    private fun checkAndAnnounceHour() {
        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)

        // Only announce from 7 AM (7) through 9 PM (21) inclusive
        if (hour24 in 7..21 && hour24 != lastAnnouncedHour) {
            lastAnnouncedHour = hour24
            val hour12 = when {
                hour24 == 0 -> 12
                hour24 > 12 -> hour24 - 12
                else -> hour24
            }
            val marathiText = marathiHourText(hour24, hour12)
            speakInLanguage(marathiText, marathiLocale, "It's $hour12 o'clock")
        }
    }

    private fun marathiHourText(hour24: Int, hour12: Int): String {
        val partOfDay = when (hour24) {
            in 7..11 -> "सकाळचे"
            12 -> "दुपारचे"
            in 13..16 -> "दुपारचे"
            in 17..19 -> "संध्याकाळचे"
            else -> "रात्रीचे"
        }
        return "$partOfDay $hour12 वाजले आहेत"
    }

    private fun speakInLanguage(text: String, locale: Locale, fallbackEnglish: String) {
        if (!ttsReady) return
        val availability = tts.isLanguageAvailable(locale)
        val useMarathi = availability >= TextToSpeech.LANG_AVAILABLE

        activeUtterances.incrementAndGet()
        wakeLock?.acquire(20_000L)
        requestTransientAudioFocus()

        if (useMarathi) {
            val result = tts.setLanguage(locale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.language = Locale.US
                tts.speak(fallbackEnglish, TextToSpeech.QUEUE_ADD, null, "hour_fallback_${System.nanoTime()}")
                return
            }
            tts.speak(text, TextToSpeech.QUEUE_ADD, null, "hour_mr_${System.nanoTime()}")
        } else {
            tts.language = Locale.US
            tts.speak(fallbackEnglish, TextToSpeech.QUEUE_ADD, null, "hour_fallback_${System.nanoTime()}")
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
        if (!ttsReady) return
        activeUtterances.incrementAndGet()
        wakeLock?.acquire(20_000L)
        requestTransientAudioFocus()
        val utteranceId = "step_${System.nanoTime()}"
        val result = tts.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            releaseAudioAndWakeLockIfIdle()
        }
    }

    private fun requestTransientAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest != null) return
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (::tts.isInitialized) {
                            tts.stop()
                        }
                        releaseAudioAndWakeLockIfIdle()
                    }
                }
            }
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusListener)
                .setAcceptsDelayedFocusGain(true)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun releaseAudioAndWakeLockIfIdle() {
        val remaining = activeUtterances.decrementAndGet().coerceAtLeast(0)
        activeUtterances.set(remaining)
        if (remaining == 0) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            }
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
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
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("StepVoice Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        sensorManager.unregisterListener(this)
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean("is_running", false)
            .apply()
        activeUtterances.set(0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        }
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        hourlyHandler.removeCallbacks(hourlyCheckRunnable)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}