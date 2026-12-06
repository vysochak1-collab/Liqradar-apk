package com.liqradar.v30

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MonitorService : Service() {

    companion object {
        const val CHANNEL_STATUS = "liqradar_bg_status"
        const val CHANNEL_ALERTS = "liqradar_trade_alerts"
        const val NOTIF_STATUS_ID = 1001
        const val ACTION_START = "com.liqradar.v30.START"
        const val ACTION_STOP = "com.liqradar.v30.STOP"
        const val ACTION_SCAN_NOW = "com.liqradar.v30.SCAN_NOW"

        @Volatile
        var isRunning: Boolean = false
    }

    private var scheduler: ScheduledExecutorService? = null
    private val scanBusy = AtomicBoolean(false)
    private var alertCounter = 2000

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                PrefsStore.setBgEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SCAN_NOW -> {
                ensureForeground("LiqRadar v30 • Ручний скан 5 монет...")
                if (scheduler == null || scheduler!!.isShutdown) {
                    scheduler = Executors.newSingleThreadScheduledExecutor()
                }
                scheduler?.execute { executeScanCycle() }
                return START_STICKY
            }
        }

        PrefsStore.setBgEnabled(this, true)
        isRunning = true
        ensureForeground("LiqRadar v30 • 24/7 фоновий моніторинг активний")

        if (scheduler == null || scheduler!!.isShutdown) {
            scheduler = Executors.newSingleThreadScheduledExecutor()
            scheduler!!.scheduleWithFixedDelay(
                { executeScanCycle() },
                3L,
                60L,
                TimeUnit.SECONDS
            )
        }
        return START_STICKY
    }

    private fun ensureForeground(text: String) {
        val notif = buildStatusNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_STATUS_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_STATUS_ID, notif)
        }
    }

    private fun executeScanCycle() {
        if (!scanBusy.compareAndSet(false, true)) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiqRadarV30::ScanWakeLock")
        try {
            wl.acquire(25_000L)
            val summary = QuantEngine.runScanCycle(this)
            updateStatusNotification(summary.statusLine)

            val token = PrefsStore.getTgToken(this)
            val chatId = PrefsStore.getTgChatId(this)
            val onSig = PrefsStore.isTgOnSignal(this)
            val onClose = PrefsStore.isTgOnClose(this)
            val onCrash = PrefsStore.isTgOnBtcCrash(this)

            for (a in summary.alerts) {
                postLocalAlert(a.title, a.shortBody)
                val shouldTg = when {
                    a.title.startsWith("⚡") -> onCrash
                    a.isExit -> onClose || onSig
                    else -> onSig
                }
                if (shouldTg && token.isNotBlank() && chatId.isNotBlank()) {
                    ExchangeClient.sendTelegram(token, chatId, a.telegramHtml)
                }
            }
        } catch (e: Exception) {
            val msg = "Помилка мережі: ${e.message ?: "retry 60s"}"
            PrefsStore.setLastStatus(this, msg)
            updateStatusNotification(msg)
        } finally {
            try { if (wl.isHeld) wl.release() } catch (_: Exception) {}
            scanBusy.set(false)
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val statusCh = NotificationChannel(
            CHANNEL_STATUS,
            "Фоновий моніторинг LiqRadar",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Постійний статус сканування 5 монет у фоні"
            setShowBadge(false)
        }
        val alertCh = NotificationChannel(
            CHANNEL_ALERTS,
            "Торгові сигнали LiqRadar",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Входи, динамічні виходи та BTC-Щит"
            enableVibration(true)
        }
        nm.createNotificationChannel(statusCh)
        nm.createNotificationChannel(alertCh)
    }

    private fun buildStatusNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, MonitorService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("LiqRadar v30 • Фон 24/7")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Зупинити", stopIntent)
            .build()
    }

    private fun updateStatusNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_STATUS_ID, buildStatusNotification(text))
    }

    private fun postLocalAlert(title: String, body: String) {
        val openIntent = PendingIntent.getActivity(
            this, alertCounter,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(++alertCounter, n)
    }

    override fun onDestroy() {
        isRunning = false
        scheduler?.shutdownNow()
        scheduler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
