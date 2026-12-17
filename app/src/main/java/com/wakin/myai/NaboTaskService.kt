package com.wakin.myai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

class NaboTaskService : Service() {

    companion object {
        const val CHANNEL_ID = "nabo_bg_task"
        const val NOTIF_ID = 88

        @Volatile var running = false
        @Volatile var percent = 0
        @Volatile var stepText = ""
        @Volatile var etaText = ""
        @Volatile var onProgressChanged: (() -> Unit)? = null
        @Volatile var onTaskMessage: ((String, String) -> Unit)? = null

        fun startYouTubePack(ctx: Context, topic: String, format: String, language: String) {
            val i = Intent(ctx, NaboTaskService::class.java).apply {
                putExtra("type", "yt_pack")
                putExtra("topic", topic)
                putExtra("format", format)
                putExtra("language", language)
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
            else ctx.startService(i)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = intent?.getStringExtra("type") ?: return START_NOT_STICKY
        if (running) return START_STICKY

        running = true
        percent = 2
        stepText = "কাজ শুরু হচ্ছে..."
        etaText = "~55s"
        acquireWakeLock()
        startFg()
        notifyUi()

        if (type == "yt_pack") {
            val topic = intent.getStringExtra("topic") ?: "Story"
            val format = intent.getStringExtra("format") ?: "shorts"
            val language = intent.getStringExtra("language") ?: "Bangla"
            thread(name = "NaboBgTask") {
                try {
                    val res = YouTubeStudioHelper.createVideoPack(
                        ctx = this,
                        topic = topic,
                        format = format,
                        language = language
                    ) { pct, step, etaSec ->
                        percent = pct.coerceIn(0, 100)
                        stepText = step
                        etaText = if (etaSec > 0) "~${etaSec}s বাকি" else "প্রায় শেষ"
                        updateNotif()
                        notifyUi()
                    }
                    percent = 100
                    stepText = "কাজ শেষ!"
                    etaText = "Done"
                    updateNotif()
                    logToChat("ai", res.replyText)
                    if (res.noteText.isNotEmpty()) logToChat("note", res.noteText)
                } catch (e: Exception) {
                    NaboDiagnostics.logError(this, "BgTask", e.message ?: "Task failed")
                    logToChat("note", "Task Error: ${e.message}")
                } finally {
                    running = false
                    notifyUi()
                    releaseWakeLock()
                    stopForeground(true)
                    stopSelf()
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Nabo Background Tasks", NotificationManager.IMPORTANCE_LOW)
        )
        val n = buildNotif()
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (_: Exception) {
                startForeground(NOTIF_ID, n)
            }
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotif(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 81, Intent(this, MainActivity::class.java), flags)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Nabo কাজ করছে • $percent\% ($etaText)")
            .setContentText(stepText)
            .setProgress(100, percent, false)
            .setContentIntent(openPi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotif() {
        if (!running) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotif())
        } catch (_: Exception) {}
    }

    private fun notifyUi() {
        handler.post { onProgressChanged?.invoke() }
    }

    private fun logToChat(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        try {
            val chatId = LifetimeChatStore.getActiveId(this)
            val ui = ArrayList(LifetimeChatStore.loadUi(this, chatId))
            val api = LifetimeChatStore.loadApi(this, chatId)
            ui.add(ChatHistoryStore.UiMsg(role, clean))
            if (role == "ai") {
                api.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", clean))))
            }
            LifetimeChatStore.saveChat(this, chatId, ui, api)
            handler.post { onTaskMessage?.invoke(role, clean) }
        } catch (_: Exception) {}
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myai:bg_task").apply {
                setReferenceCounted(false)
                acquire(15 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onDestroy() {
        running = false
        releaseWakeLock()
        notifyUi()
        super.onDestroy()
    }
}