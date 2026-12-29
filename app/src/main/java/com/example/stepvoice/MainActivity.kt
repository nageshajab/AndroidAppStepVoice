package com.example.stepvoice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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

class MainActivity : AppCompatActivity() {

    private lateinit var layoutSetup: LinearLayout
    private lateinit var layoutRunning: LinearLayout
    private lateinit var etInterval: EditText
    private lateinit var tvTodaySteps: TextView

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
            startStepService()
        } else {
            Toast.makeText(this, "Physical activity permission is required.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        layoutSetup = findViewById(R.id.layoutSetup)
        layoutRunning = findViewById(R.id.layoutRunning)
        etInterval = findViewById(R.id.etInterval)
        tvTodaySteps = findViewById(R.id.tvTodaySteps)

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            requestPermissionsAndStart()
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, StepVoiceService::class.java))
            showSetupScreen()
        }
    }

    override fun onStart() {
        super.onStart()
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

    private fun showSetupScreen() {
        layoutRunning.visibility = View.GONE
        layoutSetup.visibility = View.VISIBLE
    }

    private fun showRunningScreen() {
        layoutSetup.visibility = View.GONE
        layoutRunning.visibility = View.VISIBLE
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
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startStepService()
        }
    }

    private fun startStepService() {
        val interval = etInterval.text.toString().toIntOrNull() ?: 500
        if (interval < 1) {
            Toast.makeText(this, "Enter a number greater than 0", Toast.LENGTH_SHORT).show()
            return
        }

        tvTodaySteps.text = "0"
        showRunningScreen()

        val serviceIntent = Intent(this, StepVoiceService::class.java).apply {
            putExtra(StepVoiceService.EXTRA_INTERVAL, interval)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }
}