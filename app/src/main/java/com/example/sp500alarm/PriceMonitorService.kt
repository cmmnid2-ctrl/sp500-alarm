package com.example.sp500alarm // 본인 패키지명으로 변경하세요

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.*
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

class PriceMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient()
    private var mediaPlayer: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var targetPrice: Double = 0.0
    private var isAbove: Boolean = true
    private var isRunning = false

    companion object {
        const val CHANNEL_ID = "SP500MonitorChannel"
        const val ACTION_UPDATE_UI = "com.example.sp500alarm.UPDATE_UI"
        const val ACTION_STOP_ALARM = "com.example.sp500alarm.STOP_ALARM"
    }

    private val checkTask = object : Runnable {
        override fun run() {
            if (!isRunning) return
            fetchPriceAndCheck()
            // 정확히 1분(60초) 뒤 재실행
            handler.postDelayed(this, 60_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SP500Alarm::WakeLock")
        wakeLock?.acquire(10 * 60 * 60 * 1000L) // 최대 10시간 유지
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALARM) {
            stopAlarmSound()
            return START_NOT_STICKY
        }

        targetPrice = intent?.getDoubleExtra("TARGET_PRICE", 0.0) ?: 0.0
        isAbove = intent?.getBooleanExtra("IS_ABOVE", true) ?: true

        val notification = buildNotification("S&P 500 선물 감시 중 (목표: $targetPrice)")
        startForeground(1, notification)

        if (!isRunning) {
            isRunning = true
            handler.post(checkTask)
        }

        return START_STICKY
    }

    private fun fetchPriceAndCheck() {
        Thread {
            try {
                // Yahoo Finance ES=F (S&P 500 E-Mini 연속선물) 1분봉 데이터 요청
                val request = Request.Builder()
                    .url("https://yahoo.com")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: return@Thread
                        val json = JSONObject(body)
                        val meta = json.getJSONObject("chart")
                            .getJSONArray("result")
                            .getJSONObject(0)
                            .getJSONObject("meta")

                        val currentPrice = meta.getDouble("regularMarketPrice")
                        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

                        // 메인 화면 UI 업데이트 브로드캐스트 전송
                        val updateIntent = Intent(ACTION_UPDATE_UI).apply {
                            putExtra("PRICE", currentPrice)
                            putExtra("TIME", timeStr)
                        }
                        sendBroadcast(updateIntent)

                        // 상단바 알림 텍스트 갱신
                        val dirText = if (isAbove) "상향" else "하향"
                        val notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        notifManager.notify(1, buildNotification("현재가: $currentPrice / 목표: $targetPrice ($dirText)"))

                        // 돌파 조건 확인
                        val triggered = if (isAbove) currentPrice >= targetPrice else currentPrice <= targetPrice
                        if (triggered) {
                            handler.post { triggerAlarm(currentPrice) }
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun triggerAlarm(currentPrice: Double) {
        if (mediaPlayer?.isPlaying == true) return

        // 1. 기본 알람 소리 재생 (무음 모드에서도 알람 볼륨으로 재생)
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

        // 2. UI에 알람 울림 알림
        val alarmIntent = Intent(ACTION_UPDATE_UI).apply {
            putExtra("ALARM_TRIGGERED", true)
            putExtra("PRICE", currentPrice)
        }
        sendBroadcast(alarmIntent)
    }

    private fun stopAlarmSound() {
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
    }

    private fun buildNotification(contentText: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("S&P 500 선물 가격 알람")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "S&P 500 모니터링 채널",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(checkTask)
        stopAlarmSound()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
