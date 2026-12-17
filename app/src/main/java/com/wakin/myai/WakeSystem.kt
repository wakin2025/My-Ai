package com.wakin.myai

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.sqrt

object SpeakerStore {
    private const val PREFS = "myai_spk"
    private const val KEY = "vec"
    private const val ON = "on"

    fun has(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)

    fun isEnabled(ctx: Context): Boolean =
        has(ctx) && ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ON, enabled).apply()
    }

    fun save(ctx: Context, vec: FloatArray) {
        val arr = JSONArray()
        for (v in vec) arr.put(v.toDouble())
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, arr.toString())
            .putBoolean(ON, true)
            .apply()
    }

    fun load(ctx: Context): FloatArray? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return null
        return try {
            val arr = JSONArray(s)
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (e: Exception) {
            null
        }
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).putBoolean(ON, false).apply()
    }

    fun extractSpk(jsonStr: String): FloatArray? {
        return try {
            val arr = JSONObject(jsonStr).optJSONArray("spk") ?: return null
            if (arr.length() == 0) return null
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (e: Exception) {
            null
        }
    }

    fun similarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom == 0.0) 0f else (dot / denom).toFloat()
    }
}

object VoskFiles {
    const val MODEL_HOST = "alphacephei.com"
    const val MODEL_PATH = "/vosk/models/vosk-model-small-en-us-0.15.zip"
    const val MODEL_DIR = "vosk-model-small-en-us-0.15"

    const val SPK_PATH = "/vosk/models/vosk-model-spk-0.4.zip"
    const val SPK_DIR = "vosk-model-spk-0.4"

    fun ensureMainModel(ctx: Context, onStatus: (String) -> Unit): File {
        val root = File(ctx.filesDir, "vosk")
        val marker = File(root, "ready")
        if (!marker.exists()) {
            root.mkdirs()
            onStatus("Prothom bar: main model namachhi (~40MB)...")
            val zip = File(ctx.cacheDir, "model.zip")
            download(URL("https", MODEL_HOST, MODEL_PATH), zip)
            onStatus("Main model khulchi...")
            unzip(zip, root)
            zip.delete()
            marker.writeText("ok")
        }
        return File(root, MODEL_DIR)
    }

    fun ensureSpkModel(ctx: Context, onStatus: (String) -> Unit): File {
        val root = File(ctx.filesDir, "vosk-spk")
        val marker = File(root, "ready")
        if (!marker.exists()) {
            root.mkdirs()
            onStatus("Voice model namachhi (~13MB)...")
            val zip = File(ctx.cacheDir, "spk.zip")
            download(URL("https", MODEL_HOST, SPK_PATH), zip)
            onStatus("Voice model khulchi...")
            unzip(zip, root)
            zip.delete()
            marker.writeText("ok")
        }
        return File(root, SPK_DIR)
    }

    private fun download(url: URL, out: File) {
        var lastErr: Exception? = null
        for (attempt in 1..6) {
            try {
                val existing = if (out.exists()) out.length() else 0L
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 30000
                conn.readTimeout = 45000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                if (existing > 0L) {
                    conn.setRequestProperty("Range", "bytes=$existing-")
                }
                val code = conn.responseCode
                val append = (code == 206 && existing > 0L)
                if (code !in 200..299 && code != 206) {
                    throw Exception("HTTP $code")
                }
                conn.inputStream.use { inp ->
                    java.io.FileOutputStream(out, append).use { o ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            o.write(buf, 0, n)
                        }
                    }
                }
                return
            } catch (e: Exception) {
                lastErr = e
                try { Thread.sleep(2000L * attempt) } catch (_: Exception) {}
            }
        }
        throw (lastErr ?: Exception("Download failed"))
    }

    private fun download(url: URL, out: File) {
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 45000
        conn.readTimeout = 180000
        conn.instanceFollowRedirects = true
        conn.inputStream.use { inp ->
            out.outputStream().use { o -> inp.copyTo(o) }
        }
    }

    private fun unzip(zipFile: File, destDir: File) {
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val f = File(destDir, entry.name)
                if (entry.isDirectory) {
                    f.mkdirs()
                } else {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { o -> zis.copyTo(o) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
}

object VoiceEnroller {
    fun enroll(
        ctx: Context,
        onStatus: (String) -> Unit,
        onDone: (Boolean, String) -> Unit
    ) {
        thread {
            var model: Model? = null
            var spkModel: SpeakerModel? = null
            var rec: Recognizer? = null
            var audio: AudioRecord? = null
            try {
                val mainDir = VoskFiles.ensureMainModel(ctx, onStatus)
                val spkDir = VoskFiles.ensureSpkModel(ctx, onStatus)

                onStatus("Model load hocche...")
                model = Model(mainDir.absolutePath)
                spkModel = SpeakerModel(spkDir.absolutePath)
                rec = Recognizer(model, 16000.0f)
                rec.setSpeakerModel(spkModel)

                val minBuf = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                audio = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 4096)
                )
                if (audio.state != AudioRecord.STATE_INITIALIZED) {
                    onDone(false, "Mic chalu kora jayni.")
                    return@thread
                }

                onStatus("Ekhon bolo: 'Nabo, amar kotha shuno' (4 second)...")
                audio.startRecording()
                val buf = ShortArray(2048)
                var total = 0
                val targetSamples = 16000 * 4
                while (total < targetSamples) {
                    val n = audio.read(buf, 0, buf.size)
                    if (n > 0) {
                        rec.acceptWaveForm(buf, n)
                        total += n
                    }
                }
                audio.stop()

                val res = rec.finalResult
                val vec = SpeakerStore.extractSpk(res)
                if (vec == null) {
                    onDone(false, "Voice bujha jayni, ektu jore abar try koro.")
                } else {
                    SpeakerStore.save(ctx, vec)
                    onDone(true, "Tomar voice save hoye geche! Ekhon shudhu tomar voice-ei Nabo jagbe.")
                }
            } catch (e: Throwable) {
                onDone(false, "Shomossha hoyeche: " + (e.message ?: e.toString()).take(80))
            } finally {
                try { audio?.release() } catch (e: Exception) {}
                try { rec?.close() } catch (e: Exception) {}
                try { spkModel?.close() } catch (e: Exception) {}
                try { model?.close() } catch (e: Exception) {}
            }
        }
    }
}

class WakeService : Service() {

    companion object {
        @Volatile
        var instance: WakeService? = null

        const val CHANNEL = "myai_wake"
        const val NOTIF_ID = 7

        val WORDS = listOf("nabo", "nobo", "noble", "nova")
        val IGNORE_WORDS = listOf("no", "nah", "not", "now", "know", "name", "[unk]")
        const val VOICE_THRESHOLD = 0.28f
    }

    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var spkModel: SpeakerModel? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var listenLock: PowerManager.WakeLock? = null

    private var bgRecognizer: SpeechRecognizer? = null
    private var bgTts: TextToSpeech? = null
    private var bgTtsReady = false

    @Volatile private var alive = true
    @Volatile private var ready = false
    @Volatile private var bgActiveMode = false
    @Volatile private var bgListening = false
    @Volatile private var singleCommandMode = false
    private var started = false
    private var paused = false
    private var lastTrigger = 0L

    private val resumeTask = Runnable {
        paused = false
        if (!bgActiveMode) startListening()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        WakeWatchdog.schedule(this)
        bgTts = TextToSpeech(this) { status ->
            bgTtsReady = (status == TextToSpeech.SUCCESS)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (getSharedPreferences("myai", Context.MODE_PRIVATE).getBoolean("wake_on", false)) {
            WakeWatchdog.scheduleSoon(this)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            getSharedPreferences("myai", Context.MODE_PRIVATE).edit().putBoolean("wake_on", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground("Nabo shuru hocche...")
        if (!started) {
            started = true
            thread { prepareModel() }
        }
        return START_STICKY
    }

    private fun isAccessibilityReady(): Boolean {
        if (WaSendService.instance != null) return true
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.contains("$packageName/") && s.contains("WaSendService")
    }

    private fun warnNeedAccessibility(): Boolean {
        if (isAccessibilityReady()) return false
        val msg = "আগে ফোনের Settings থেকে Accessibility-তে MyAI চালু করো।"
        logToChat("ai", msg)
        speakBg(msg)
        try {
            val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
        } catch (_: Exception) {}
        return true
    }

    private fun logToChat(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        try {
            val chatId = LifetimeChatStore.getActiveId(this)
            val ui = ArrayList(LifetimeChatStore.loadUi(this, chatId))
            val api = LifetimeChatStore.loadApi(this, chatId)
            ui.add(ChatHistoryStore.UiMsg(role, clean))
            if (role == "user") {
                api.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", clean))))
            }
            LifetimeChatStore.saveChat(this, chatId, ui, api)
        } catch (_: Exception) {}
    }

    private fun isMediaOrCallActive(): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val inCall = am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
            inCall || am.isMusicActive
        } catch (e: Exception) {
            false
        }
    }

    private fun muteSystemBeepBriefly() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
            handler.postDelayed({
                try {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                } catch (_: Exception) {}
            }, 500L)
        } catch (_: Exception) {}
    }

    private fun acquireListenLock() {
        if (listenLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            listenLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myai:listen").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {}
    }

    private fun releaseListenLock() {
        try {
            if (listenLock?.isHeld == true) listenLock?.release()
        } catch (e: Exception) {}
        listenLock = null
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), flags)
        val stopIntent = Intent(this, WakeService::class.java)
        stopIntent.action = "STOP"
        val stop = PendingIntent.getService(this, 4, stopIntent, flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Nabo")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Bondho",
                    stop
                ).build()
            )
            .build()
    }

    private fun goForeground(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Nabo", NotificationManager.IMPORTANCE_LOW)
        )
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification(text: String) {
        if (!alive) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun prepareModel() {
        try {
            val mainDir = VoskFiles.ensureMainModel(this) { updateNotification(it) }
            val spkDir = VoskFiles.ensureSpkModel(this) { updateNotification(it) }
            if (!alive) return

            updateNotification("Model load hocche...")
            val m = Model(mainDir.absolutePath)
            val sm = SpeakerModel(spkDir.absolutePath)
            val grammar = JSONArray(WORDS + IGNORE_WORDS).toString()
            val r = Recognizer(m, 16000.0f, grammar)
            r.setSpeakerModel(sm)

            model = m
            spkModel = sm
            recognizer = r
            ready = true
            handler.post { if (alive && !paused && !bgActiveMode) startListening() }
        } catch (e: Throwable) {
            updateNotification("Nabo shuru hoyni: " + (e.message ?: e.toString()).take(80))
        }
    }

    private fun restartListening() {
        if (!alive || !ready || paused || bgActiveMode) return
        try { speech?.stop() } catch (e: Exception) {}
        try { speech?.shutdown() } catch (e: Exception) {}
        speech = null
        startListening()
    }

    private fun startListening() {
        if (!alive || !ready || paused || bgActiveMode) return
        if (speech != null) return
        val r = recognizer ?: return
        try {
            acquireListenLock()
            val s = SpeechService(r, 16000.0f)
            speech = s
            val status = if (SpeakerStore.isEnabled(this)) {
                "Shudhu tomar voice-er jonno shunchi..."
            } else {
                "'Nabo' bolle jagbo..."
            }
            updateNotification(status)
            s.startListening(object : VoskListener {
                override fun onPartialResult(hypothesis: String?) {
                    if (SpeakerStore.isEnabled(this@WakeService)) return
                    if (hasWakeWord(hypothesis, "partial")) triggerWake()
                }

                override fun onResult(hypothesis: String?) {
                    if (!hasWakeWord(hypothesis, "text")) return
                    if (!SpeakerStore.isEnabled(this@WakeService)) {
                        triggerWake()
                        return
                    }
                    val saved = SpeakerStore.load(this@WakeService)
                    if (saved == null) {
                        triggerWake()
                        return
                    }
                    val spk = SpeakerStore.extractSpk(hypothesis ?: "")
                    if (spk == null) {
                        updateNotification("Shobdo khub chhoto, ektu lombo kore 'Nabo' bolo")
                        return
                    }
                    val score = SpeakerStore.similarity(saved, spk)
                    val pct = (score * 100).toInt()
                    if (score >= VOICE_THRESHOLD) {
                        updateNotification("Tomar voice ($pct%) - Background-e shunchi")
                        triggerWake()
                    } else {
                        updateNotification("Onno voice ($pct%) - jagini")
                    }
                }

                override fun onFinalResult(hypothesis: String?) {}

                override fun onError(exception: Exception?) {
                    handler.postDelayed({ restartListening() }, 2000)
                }

                override fun onTimeout() {
                    handler.postDelayed({ restartListening() }, 1000)
                }
            })
        } catch (e: Exception) {
            updateNotification("Mic shomossha: " + (e.message ?: "").take(60))
            handler.postDelayed({ restartListening() }, 3000)
        }
    }

    private fun hasWakeWord(jsonStr: String?, key: String): Boolean {
        if (jsonStr.isNullOrEmpty()) return false
        val t = try {
            JSONObject(jsonStr).optString(key, "").lowercase(Locale.ROOT)
        } catch (e: Exception) {
            return false
        }
        val tokens = t.split(" ").filter { it.isNotEmpty() }
        return tokens.any { it in WORDS }
    }

    private fun triggerWake() {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 2500L) return
        lastTrigger = now
        handler.post {
            if (bgActiveMode) return@post
            stopVoskOnly()
            bgActiveMode = true
            singleCommandMode = isMediaOrCallActive()
            acquireListenLock()
            try { ToneGenerator(AudioManager.STREAM_MUSIC, 75).startTone(ToneGenerator.TONE_PROP_ACK, 130) } catch (_: Exception) {}
            updateNotification(
                if (singleCommandMode) "Nabo Shunchi (1 command)..."
                else "Nabo Active — 'Ghumao' na bola porjonto shunchi"
            )
            handler.postDelayed({ startBgMic() }, 200L)
        }
    }

    private fun stopVoskOnly() {
        try { speech?.stop() } catch (_: Exception) {}
        try { speech?.shutdown() } catch (_: Exception) {}
        speech = null
    }

    private fun stopBgMic() {
        bgListening = false
        try { bgRecognizer?.cancel(); bgRecognizer?.destroy() } catch (_: Exception) {}
        bgRecognizer = null
    }

    private fun exitBgActiveMode(silent: Boolean = false) {
        bgActiveMode = false
        singleCommandMode = false
        stopBgMic()
        if (!silent) {
            try { ToneGenerator(AudioManager.STREAM_MUSIC, 75).startTone(ToneGenerator.TONE_PROP_NACK, 150) } catch (_: Exception) {}
        }
        updateNotification("'Nabo' bolle abar jagbo...")
        handler.postDelayed({
            if (alive && !paused && !bgActiveMode) startListening()
        }, 700L)
    }

    private fun speakBg(text: String) {
        val t = bgTts ?: return
        if (!bgTtsReady || text.isBlank()) return
        val tag = when {
            text.any { it in '\u0980'..'\u09FF' } -> "bn-BD"
            text.any { it in '\u0900'..'\u097F' } -> "hi-IN"
            else -> "en-US"
        }
        t.setLanguage(Locale.forLanguageTag(tag))
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nabo_bg")
    }

    private fun finishBgTurn(enteredMedia: Boolean) {
        if (!alive || !bgActiveMode || paused) return
        if (singleCommandMode || enteredMedia || isMediaOrCallActive()) {
            exitBgActiveMode(silent = true)
        } else {
            handler.postDelayed({ startBgMic() }, 250L)
        }
    }

    private fun startBgMic() {
        if (!alive || !bgActiveMode || paused) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        if (!singleCommandMode && isMediaOrCallActive()) {
            exitBgActiveMode(silent = true)
            return
        }

        stopBgMic()
        muteSystemBeepBriefly()

        val r = SpeechRecognizer.createSpeechRecognizer(this)
        bgRecognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { bgListening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { bgListening = false }

            override fun onError(error: Int) {
                bgListening = false
                if (!alive || !bgActiveMode || paused) return
                if (singleCommandMode || isMediaOrCallActive()) {
                    exitBgActiveMode(silent = true)
                    return
                }
                val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 900L else 250L
                handler.postDelayed({ startBgMic() }, delay)
            }

            override fun onResults(results: Bundle?) {
                bgListening = false
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                if (spoken.isEmpty()) {
                    finishBgTurn(false)
                    return
                }
                handleBgCommand(spoken) { enteredMedia ->
                    finishBgTurn(enteredMedia)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-US", "hi-IN", "bn-BD"))
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 18000L)
        }
        bgListening = true
        r.startListening(intent)
    }

    private fun tryOfflineFastCommand(raw: String, low: String): Boolean {
        if (RingService.running && (low.contains("অ্যালার্ম") || low.contains("alarm") || low.contains("বন্ধ") || low.contains("stop"))) {
            Alarms.stopRinging(this)
            logToChat("note", "Alarm stopped (Offline)")
            return true
        }

        val timeKeywords = listOf("কয়টা বাজে", "কয়টা বাজে", "সময় কত", "সময় কত", "koita baje", "koyta baje", "what time", "kitna baje", "कितने बजे")
        if (timeKeywords.any { low.contains(it) }) {
            val nowTime = SimpleDateFormat("hh:mm a", Locale.ENGLISH).format(Date())
            val msg = "এখন সময় $nowTime।"
            logToChat("ai", msg)
            speakBg(msg)
            return true
        }

        val wantsTorch = low.contains("টর্চ") || low.contains("ফ্ল্যাশ") || low.contains("লাইট") || low.contains("torch") || low.contains("flashlight")
        if (wantsTorch) {
            val turnOff = low.contains("বন্ধ") || low.contains("অফ") || low.contains("নেভা") || low.contains("off") || low.contains("bondho")
            val turnOn = low.contains("জ্বালা") || low.contains("অন") || low.contains("চালু") || low.contains("on") || low.contains("chalu") || low.contains("jalao")
            if (turnOff || turnOn) {
                val on = !turnOff
                if (PhoneControl.setTorch(this, on)) {
                    logToChat("note", if (on) "Torch ON (Offline)" else "Torch OFF (Offline)")
                    return true
                }
            }
        }

        if (low.contains("ভলিউম") || low.contains("সাউন্ড") || low.contains("আওয়াজ") || low.contains("আওয়াজ") || low.contains("volume") || low.contains("sound")) {
            val act = when {
                low.contains("মিউট") || low.contains("mute") || low.contains("বন্ধ") -> "mute"
                low.contains("কমা") || low.contains("কম") || low.contains("down") || low.contains("low") || low.contains("komao") -> "down"
                low.contains("বাড়া") || low.contains("বাড়া") || low.contains("বেশি") || low.contains("up") || low.contains("high") || low.contains("barao") -> "up"
                else -> ""
            }
            if (act.isNotEmpty()) {
                PhoneControl.changeVolume(this, act)
                logToChat("note", "Volume $act (Offline)")
                return true
            }
        }

        if (low.contains("ব্যাটারি") || low.contains("চার্জ") || low.contains("battery") || low.contains("charge")) {
            val info = DeviceStatusHelper.getBatteryInfo(this)
            logToChat("ai", info)
            speakBg(info)
            return true
        }

        val offline = try { OfflineCommandHelper.tryHandle(this, raw) } catch (_: Exception) { null }
        if (offline != null) {
            if (offline.reply.isNotEmpty()) logToChat("ai", offline.reply)
            if (offline.note.isNotEmpty()) logToChat("note", offline.note)
            if (!offline.silent && offline.reply.isNotEmpty()) speakBg(offline.reply)
            return true
        }

        return false
    }

    private fun resolveBgCommandWithAi(raw: String, onDone: (Boolean) -> Unit) {
        val pairs = ApiKeyManager.getActivePairs(this, think = false)
        if (pairs.isEmpty()) {
            logToChat("note", "BG Error: API Key nai")
            onDone(false)
            return
        }
        val screenCtx = ScreenReaderHelper.getScreenSummary().take(250)
        thread {
            var json: JSONObject? = null
            var lastErr = ""
            val prompt = """
You are Nabo's smart multi-language brain (auto-detect Bangla, Banglish, Hindi, Hinglish, English).
The phone's mic may transcribe Hindi or English words phonetically in Bangla script with errors!
Examples:
- "ইউটিউবে হাম নাবা মেরে গানটা প্লে করো" -> {"action":"play_song","app":"youtube","song":"Humnava Mere"}
- "ইউটিউবে চল গানটা প্লে করো" -> {"action":"play_song","app":"youtube","song":"Choo Lo"}
- "ইউটিউবে আরিজু গানটা প্লে করো" -> {"action":"play_song","app":"youtube","song":"Aarzu"}
- "সাজবার ওপেন কর" -> {"action":"screen_action","type":"smart_search","text":"","index":1}

Screen: $screenCtx
User said: "$raw"

Understand the user's TRUE intent regardless of language or STT spelling errors, and return ONLY ONE compact JSON (no markdown):
1. Play a song/video (YouTube/Vanced/PLAYit/Spotify): {"action":"play_song","app":"youtube|playit|vanced|spotify","song":"Exact corrected song/video name"}
2. Other multi-step phone task (send message, navigate apps, settings): {"action":"autonomous_task","goal":"Clear English instruction"}
3. Instant 1-tap screen action: {"action":"screen_action","type":"smart_search|open_search|submit_search|type_text|click_nth|click_send|next_reel|prev_reel|open_reels|like|comment|copy_screen|paste_text|click_call|back|home","text":"exact text in requested script","index":1}
4. Open app only: {"action":"open_app","app":"youtube|facebook|instagram|whatsapp|messenger|chrome|settings|camera|gallery|spotify|tiktok|telegram|maps"}
5. Call: {"action":"call_action","type":"answer|reject"}
6. Stop mic: {"action":"stop_mic"}
7. Short chat reply: {"action":"reply","text":"1-line natural reply in user's exact language"}
""".trimIndent()

            for ((k, model) in pairs) {
                try {
                    val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", k)
                    conn.connectTimeout = 7000
                    conn.readTimeout = 11000
                    conn.doOutput = true

                    val body = JSONObject()
                        .put("generationConfig", JSONObject().put("temperature", 0.15).put("maxOutputTokens", 512))
                        .put(
                            "contents",
                            JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                        )
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val resp = conn.inputStream.bufferedReader().use { it.readText() }
                        var text = JSONObject(resp)
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")?.optJSONObject(0)
                            ?.optString("text", "")?.trim() ?: ""
                        text = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                        val start = text.indexOf('{')
                        val end = text.lastIndexOf('}')
                        if (start >= 0 && end > start) {
                            ModelManager.markWorking(this, model, think = false)
                            json = JSONObject(text.substring(start, end + 1))
                            break
                        }
                        lastErr = "Bad JSON ($model)"
                    } else {
                        if (code == 429) ApiKeyManager.markRateLimited(k, model)
                        lastErr = "HTTP $code ($model)"
                    }
                } catch (e: Exception) {
                    lastErr = e.javaClass.simpleName
                }
            }

            handler.post {
                val obj = json
                if (obj == null) {
                    if (lastErr.isNotEmpty()) logToChat("note", "BG AI Error: $lastErr")
                    onDone(false)
                    return@post
                }
                val act = obj.optString("action", "")
                var enteredMedia = false
                when (act) {
                    "stop_mic" -> {
                        NaboAgent.stop("User stopped")
                        logToChat("note", "Background mic stopped")
                        exitBgActiveMode(silent = false)
                        return@post
                    }
                    "play_song" -> {
                        val app = obj.optString("app", "youtube").trim()
                        val song = obj.optString("song", "").trim()
                        if (song.isNotEmpty()) {
                            val note = AppHelper.playSong(this, listOf(app), song)
                            if (note.isNotEmpty()) logToChat("note", note)
                            if (!warnNeedAccessibility()) {
                                NaboAgent.start(this, "Click and play the matching video for '$song' on the current screen, and skip any ads", 1100L)
                            }
                            enteredMedia = true
                        }
                    }
                    "autonomous_task" -> {
                        val goal = obj.optString("goal", raw).trim()
                        if (goal.isNotEmpty() && !warnNeedAccessibility()) {
                            NaboAgent.start(this, goal, 750L)
                            enteredMedia = true
                        }
                    }
                    "open_app" -> {
                        val app = obj.optString("app", "")
                        if (app.isNotEmpty()) {
                            AppHelper.openApp(this, listOf(app))
                            logToChat("note", "Opened: $app")
                        }
                    }
                    "screen_action" -> {
                        val type = obj.optString("type", "")
                        val txt = obj.optString("text", "")
                        val idx = obj.optInt("index", 1)
                        if (type.isNotEmpty() && !warnNeedAccessibility()) {
                            ScreenActionHelper.arm(type, txt, idx)
                            logToChat("note", "Action: $type ${txt.ifEmpty { if (idx > 1) "#$idx" else "" }}".trim())
                            enteredMedia = type in listOf("next_reel", "prev_reel", "open_reels", "click_call")
                        }
                    }
                    "call_action" -> {
                        val t = obj.optString("type", "reject")
                        if (!warnNeedAccessibility()) {
                            CallControlHelper.arm(t)
                            logToChat("note", "Call: $t")
                            enteredMedia = (t == "answer")
                        }
                    }
                    "reply" -> {
                        val rep = obj.optString("text", "").trim()
                        if (rep.isNotEmpty()) {
                            logToChat("ai", rep)
                            speakBg(rep)
                        }
                    }
                }
                onDone(enteredMedia)
            }
        }
    }

    private fun handleBgCommand(raw: String, onDone: (Boolean) -> Unit) {
        val low = raw.lowercase(Locale.ROOT)
        updateNotification("Shunechi: $raw")
        logToChat("user", raw)

        val stopWords = listOf("ঘুমাও", "বন্ধ হও", "বন্ধ করো", "থামো", "চুপ করো", "ghumao", "gumaow", "bondho", "thamo", "stop", "सो जाओ", "बंद करो", "चुप रहो")
        if (stopWords.any { low.contains(it) }) {
            NaboAgent.stop("User stopped")
            logToChat("note", "Background mic stopped")
            exitBgActiveMode(silent = false)
            return
        }

        if (tryOfflineFastCommand(raw, low)) {
            onDone(false)
            return
        }

        resolveBgCommandWithAi(raw, onDone)
    }

    fun pauseListening() {
        handler.removeCallbacks(resumeTask)
        paused = true
        stopVoskOnly()
        stopBgMic()
        releaseListenLock()
    }

    fun resumeListening() {
        if (!alive) return
        handler.removeCallbacks(resumeTask)
        handler.postDelayed({
            paused = false
            if (bgActiveMode && !isMediaOrCallActive()) startBgMic() else {
                bgActiveMode = false
                startListening()
            }
        }, 900L)
    }

    override fun onDestroy() {
        alive = false
        bgActiveMode = false
        instance = null
        handler.removeCallbacksAndMessages(null)
        pauseListening()
        try { bgTts?.shutdown() } catch (_: Exception) {}
        try { recognizer?.close() } catch (_: Exception) {}
        try { spkModel?.close() } catch (_: Exception) {}
        try { model?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}

class WakeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val on = context.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getBoolean("wake_on", false)
        if (!on) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        context.startForegroundService(Intent(context, WakeService::class.java))
    }
}

object WakeWatchdog {
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val i = Intent(ctx, WakeWatchdogReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 99, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 180_000L,
            180_000L,
            pi
        )
    }

    fun scheduleSoon(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val i = Intent(ctx, WakeWatchdogReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 98, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.set(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 3000L,
            pi
        )
    }
}

class WakeWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val on = context.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getBoolean("wake_on", false)
        if (!on || WakeService.instance != null) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        context.startForegroundService(Intent(context, WakeService::class.java))
    }
}