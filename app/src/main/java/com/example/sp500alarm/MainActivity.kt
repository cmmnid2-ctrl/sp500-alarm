package com.example.sp500alarm // 본인 패키지명으로 변경하세요

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvCurrentPrice: TextView
    private lateinit var tvLastUpdate: TextView
    private lateinit var etTargetPrice: EditText
    private lateinit var rbAbove: RadioButton
    private lateinit var btnStartStop: Button
    private lateinit var btnStopAlarm: Button

    private var isMonitoring = false

    private val uiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val price = intent?.getDoubleExtra("PRICE", 0.0) ?: 0.0
            val time = intent?.getStringExtra("TIME") ?: ""
            val alarmTriggered = intent?.getBooleanExtra("ALARM_TRIGGERED", false) ?: false

            if (price > 0) {
                tvCurrentPrice.text = "현재가: $price"
            }
            if (time.isNotEmpty()) {
                tvLastUpdate.text = "마지막 확인: $time"
            }
            if (alarmTriggered) {
                btnStopAlarm.visibility = View.VISIBLE
                Toast.makeText(this@MainActivity, "목표 가격 도달! ($price)", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvCurrentPrice = findViewById(R.id.tvCurrentPrice)
        tvLastUpdate = findViewById(R.id.tvLastUpdate)
        etTargetPrice = findViewById(R.id.etTargetPrice)
        rbAbove = findViewById(R.id.rbAbove)
        btnStartStop = findViewById(R.id.btnStartStop)
        btnStopAlarm = findViewById(R.id.btnStopAlarm)

        requestNotificationPermission()

        btnStartStop.setOnClickListener {
            if (!isMonitoring) {
                startMonitoring()
            } else {
                stopMonitoring()
            }
        }

        btnStopAlarm.setOnClickListener {
            val stopAlarmIntent = Intent(this, PriceMonitorService::class.java).apply {
                action = PriceMonitorService.ACTION_STOP_ALARM
            }
            startService(stopAlarmIntent)
            btnStopAlarm.visibility = View.GONE
        }
    }

    private fun startMonitoring() {
        val targetStr = etTargetPrice.text.toString()
        val targetPrice = targetStr.toDoubleOrNull()

        if (targetPrice == null || targetPrice <= 0) {
            Toast.makeText(this, "올바른 목표 가격을 입력하세요.", Toast.LENGTH_SHORT).show()
            return
        }

        val serviceIntent = Intent(this, PriceMonitorService::class.java).apply {
            putExtra("TARGET_PRICE", targetPrice)
            putExtra("IS_ABOVE", rbAbove.isChecked)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        isMonitoring = true
        btnStartStop.text = "감시 중지"
        etTargetPrice.isEnabled = false
    }

    private fun stopMonitoring() {
        stopService(Intent(this, PriceMonitorService::class.java))
        isMonitoring = false
        btnStartStop.text = "감시 시작"
        etTargetPrice.isEnabled = true
        btnStopAlarm.visibility = View.GONE
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(PriceMonitorService.ACTION_UPDATE_UI)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(uiReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(uiReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(uiReceiver)
    }
}
