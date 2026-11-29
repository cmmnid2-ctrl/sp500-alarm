package com.example.sp500alarm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.*
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    // ★ 여기에 Twelve Data API 키(32자리 영문+숫자)를 정확히 입력하세요 ★
    private val API_KEY = "ee9e118058b745939a0e492f5dcd15bc"

    private lateinit var tvCurrentPrice: TextView
    private lateinit var tvLastUpdate: TextView
    private lateinit var etTargetPrice: EditText
    private lateinit var rbAbove: RadioButton
    private lateinit var btnStartStop: Button
    private lateinit var btnStopAlarm: Button

    private var isMonitoring = false
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private var mediaPlayer: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var targetPrice: Double = 0.0
    private var isAbove: Boolean = true

    private val checkTask = object : Runnable {
        override fun run() {
            if (!isMonitoring) return
            fetchPriceAndCheck()
            handler.postDelayed(this, 60_000L)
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

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SP500Alarm::Lock")

        requestNotificationPermission()

        btnStartStop.setOnClickListener {
            if (!isMonitoring) {
                startMonitoring()
            } else {
                stopMonitoring()
            }
        }

        btnStopAlarm.setOnClickListener {
            stopAlarmSound()
            btnStopAlarm.visibility = View.GONE
        }
    }

    private fun startMonitoring() {
        val target = etTargetPrice.text.toString().toDoubleOrNull()
        if (target == null || target <= 0) {
            Toast.makeText(this, "올바른 목표 가격을 입력하세요.", Toast.LENGTH_SHORT).show()
            return
        }

        targetPrice = target
        isAbove = rbAbove.isChecked
        isMonitoring = true

        btnStartStop.text = "감시 중지"
        etTargetPrice.isEnabled = false
        tvCurrentPrice.text = "시세 조회 중..."

        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(12 * 60 * 60 * 1000L)
        }

        handler.post(checkTask)
    }

    private fun stopMonitoring() {
        isMonitoring = false
        handler.removeCallbacks(checkTask)
        stopAlarmSound()

        btnStartStop.text = "감시 시작"
        etTargetPrice.isEnabled = true
        btnStopAlarm.visibility = View.GONE
        tvCurrentPrice.text = "Price: Stopped"

        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    private fun fetchPriceAndCheck() {
        Thread {
            var fetchedPrice: Double? = null
            var lastError = ""
            val cleanKey = API_KEY.trim()
            val symbols = listOf("ES", "SPX")

            for (sym in symbols) {
                try {
                    val req = Request.Builder()
                        .url("https://twelvedata.com")
                        .header("Accept", "application/json")
                        .header("User-Agent", "SP500AlarmApp/1.0")
                        .build()

                    client.newCall(req).execute().use { res ->
                        val body = res.body?.string()?.trim() ?: ""
                        if (body.startsWith("{")) {
                            val json = JSONObject(body)
                            if (json.has("price")) {
                                fetchedPrice = json.getString("price").toDoubleOrNull()
                            } else if (json.has("message")) {
                                lastError = json.getString("message").take(45)
                            } else {
                                lastError = "JSON: ${body.take(40)}"
                            }
                        } else {
                            lastError = "HTTP ${res.code}: ${body.take(40)}"
                        }
                    }
                } catch (e: Exception) {
                    lastError = e.localizedMessage ?: "Net Err"
                }
                if (fetchedPrice != null && fetchedPrice!! > 0) break
            }

            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            handler.post {
                if (fetchedPrice != null && fetchedPrice!! > 0) {
                    val currentPrice = fetchedPrice!!
                    tvCurrentPrice.text = "현재가: $currentPrice"
                    tvLastUpdate.text = "마지막 확인: $timeStr"

                    val triggered = if (isAbove) currentPrice >= targetPrice else currentPrice <= targetPrice
                    if (triggered) {
                        triggerAlarm(currentPrice)
                    }
                } else {
                    tvLastUpdate.text = "실패 ($lastError) - $timeStr"
                }
            }
        }.start()
    }

    private fun triggerAlarm(currentPrice: Double) {
        if (mediaPlayer?.isPlaying == true) return

        btnStopAlarm.visibility = View.VISIBLE
        Toast.makeText(this, "목표가 돌파! 현재가: $currentPrice", Toast.LENGTH_LONG).show()

        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        mediaPlayer = MediaPlayer().apply {
            setDataSource(applicationContext, alarmUri)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            isLooping = true
            prepare()
            start()
        }
    }

    private fun stopAlarmSound() {
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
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

    override fun onDestroy() {
        isMonitoring = false
        handler.removeCallbacks(checkTask)
        stopAlarmSound()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }
}
