package com.mcvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings

/** Servicio en primer plano: mantiene el micrófono y el audio vivos con Minecraft abierto. */
class VoiceService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var overlay: Overlay? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            overlay?.refresh()
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Chat de voz", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("MC Voz activo")
            .setContentText("Chat de voz de proximidad en marcha")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }

        if (wake == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mcvoz:service").also {
                it.acquire(6 * 60 * 60 * 1000L)
            }
        }

        if (intent != null) {
            VoiceEngine.start(
                VoiceEngine.Config(
                    server = intent.getStringExtra("server") ?: "",
                    room = intent.getStringExtra("room") ?: "",
                    name = intent.getStringExtra("name") ?: "",
                    host = intent.getBooleanExtra("host", false),
                    port = intent.getIntExtra("port", 19134)
                )
            )
        }
        if (intent != null && intent.getBooleanExtra("overlay", false) &&
            Settings.canDrawOverlays(this)
        ) {
            if (overlay == null) overlay = Overlay(this)
            overlay?.show()
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        overlay = null
        VoiceEngine.stop()
        try { wake?.release() } catch (_: Exception) {}
        wake = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "mcvoz"
    }
}
