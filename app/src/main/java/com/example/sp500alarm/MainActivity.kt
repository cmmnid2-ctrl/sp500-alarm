package com.example.sp500alarm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.*
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.text.SimpleDateFormat
import java.util.*
import java.util.regex.Pattern

class MainActivity : AppCompatActivity() {

    private lateinit var tvCurrentPrice: TextView
    private lateinit var tvLastUpdate: TextView
    private lateinit var etTargetPrice: EditText
    private lateinit var rbAbove: RadioButton
    private lateinit var btnStartStop: Button
    private lateinit var btnStopAlarm: Button
    private lateinit var webView: WebView

    private var isMonitoring = false
    private val handler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var targetPrice: Double = 0.0
    private var isAbove: Boolean = true

    private val TARGET_URL = "https://www.google.com/finance/quote/ESW00:CME_EMINIS?hl=ko"

    private val checkTask = object : Runnable {
        override fun run() {
            if (!isMonitoring) return
            tvCurrentPrice.text = "페이지 접속 중..."
            // 1. Google Finance 접속 (새로고침)
            webView.loadUrl(TARGET_URL)
            // 1분(60초) 뒤 반복 실행
            handler.postDelayed(this, 60_000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvCurrentPrice = findViewById(R.id.tvCurrentPrice)
        tvLastUpdate = findViewById(R.id.tvLastUpdate)
        etTargetPrice = findViewById(R.id.etTargetPrice)
        rbAbove = findViewById(R.id.rbAbove)
        btnStartStop = findViewById(R.id.btnStartStop)
        btnStopAlarm = findViewById(R.id.btnStopAlarm)

        // 화면 하단에 WebView 동적 추가 (실제 렌더링 및 캡처용)
        val rootLayout = tvCurrentPrice.parent as ViewGroup
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                600
            ).apply { topMargin = 32 }
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // Google Finance 미지원 기기 차단 우회 (PC 데스크톱 크롬 User-Agent 적용)
            settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!isMonitoring) return
                    // 페이지 로딩 완료 후 시세 숫자가 렌더링될 때까지 3초 대기 후 캡처
                    handler.postDelayed({
                        if (isMonitoring) captureAndRecognizePrice()
                    }, 3000L)
                }
            }
        }
        rootLayout.addView(webView)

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
        tvCurrentPrice.text = "중지됨"

        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    // 2. 접속 시 뜨는 WebView 화면을 비트맵 이미지로 캡처
    private fun captureAndRecognizePrice() {
        try {
            if (webView.width <= 0 || webView.height <= 0) return

            val bitmap = Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            webView.draw(canvas)

            // 3. 캡처한 이미지에서 OCR로 선물 가격 텍스트 인식
            val image = InputImage.fromBitmap(bitmap, 0)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    val rawText = visionText.text

                    // S&P 500 선물 가격 형태(예: 5,850.25 또는 7,310.50 등 4자리 이상 소수점 포함 숫자) 추출
                    val matcher = Pattern.compile("\\b([3-9],?[0-9]{3}\\.[0-9]{2})\\b").matcher(rawText)
                    var recognizedPrice: Double? = null

                    while (matcher.find()) {
                        val candidate = matcher.group(1)?.replace(",", "")?.toDoubleOrNull()
                        if (candidate != null && candidate in 3000.0..15000.0) {
                            recognizedPrice = candidate
                            break
                        }
                    }

                    if (recognizedPrice != null) {
                        tvCurrentPrice.text = "인식 현재가: $recognizedPrice"
                        tvLastUpdate.text = "마지막 캡처 인식: $timeStr"

                        // 4. 미리 설정한 목표가와 비교 후 알람 실행
                        val triggered = if (isAbove) recognizedPrice >= targetPrice else recognizedPrice <= targetPrice
                        if (triggered) {
                            triggerAlarm(recognizedPrice)
                        }
                    } else {
                        tvLastUpdate.text = "가격 숫자 미인식 ($timeStr) - 화면 로딩 대기 중"
                    }
                }
                .addOnFailureListener { e ->
                    tvLastUpdate.text = "OCR 오류: ${e.localizedMessage}"
                }
        } catch (e: Exception) {
            tvLastUpdate.text = "캡처 오류: ${e.localizedMessage}"
        }
    }

    private fun triggerAlarm(currentPrice: Double) {
        if (mediaPlayer?.isPlaying == true) return

        btnStopAlarm.visibility = View.VISIBLE
        Toast.makeText(this, "선물 목표가 돌파! 인식가: $currentPrice", Toast.LENGTH_LONG).show()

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
