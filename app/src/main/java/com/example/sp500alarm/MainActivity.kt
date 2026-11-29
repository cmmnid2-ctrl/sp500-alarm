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
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class MainActivity : AppCompatActivity() {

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
        .followRedirects(true)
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

            // 1순위: Stooq S&P 500 선물 (es.f) 공식 CSV 피드 (429 차단 없음)
            try {
                val stooqReq = Request.Builder()
                    .url("https://stooq.com")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()

                client.newCall(stooqReq).execute().use { res ->
                    if (res.isSuccessful) {
                        val csv = res.body?.string() ?: ""
                        val lines = csv.trim().lines()
                        if (lines.size >= 2) {
                            val cols = lines[1].split(",")
                            // Symbol,Date,Time,Open,High,Low,Close,Volume -> index 6이 현재가(Close)
                            if (cols.size >= 7) {
                                fetchedPrice = cols[6].trim().toDoubleOrNull()
                            }
                        }
                    } else {
                        lastError = "Stooq ${res.code}"
                    }
                }
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: "Stooq Err"
            }

            // 2순위 (백업): MarketWatch S&P 500 E-Mini 선물 웹페이지 파싱
            if (fetchedPrice == null) {
                try {
                    val mwReq = Request.Builder()
                        .url("https://marketwatch.com")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .build()

                    client.newCall(mwReq).execute().use { res ->
                        if (res.isSuccessful) {
                            val html = res.body?.string() ?: ""
                            val m = Pattern.compile("name=\"price\"\\s+content=\"([0-9,.]+)\"").matcher(html)
                            if (m.find()) {
                                fetchedPrice = m.group(1)?.replace(",", "")?.toDoubleOrNull()
                            }
                        } else {
                            lastError = "MW ${res.code}"
                        }
                    }
                } catch (e: Exception) {
                    lastError = e.localizedMessage ?: "MW Err"
                }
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
                    tvLastUpdate.text = "조회 실패 ($lastError) - $timeStr"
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
