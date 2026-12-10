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
import java.net.URLEncoder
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
    const val MODEL_URL = "[https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip](https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip)"
    const val MODEL_DIR = "vosk-model-small-en-us-0.15"

    const val SPK_URL = "[https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip](https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip)"
    const val SPK_DIR = "vosk-model-spk-0.4"

    fun ensureMainModel(ctx: Context, onStatus: (String) -> Unit): File {
        val root = File(ctx.filesDir, "vosk")
        val marker = File(root, "ready")
        if (!marker.exists()) {
            root.mkdirs()
            onStatus("Prothom bar: main model namachhi (~40MB)...")
            val zip = File(ctx.cacheDir, "model.zip")
            download(MODEL_URL, zip)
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
            download(SPK_URL, zip)
            onStatus("Voice model khulchi...")
            unzip(zip, root)
            zip.delete()
            marker.writeText("ok")
        }
        return File(root, SPK_DIR)
    }

    private fun download(urlStr: String, out: File) {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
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
            handler.postDelayed({ startBgMic() }, 250L)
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
            handler.postDelayed({ startBgMic() }, 300L)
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
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 18000L)
        }
        bgListening = true
        r.startListening(intent)
    }

    private fun extractNumber(rawLow: String): Int {
        val normalized = rawLow
            .replace('০', '0').replace('১', '1').replace('২', '2')
            .replace('৩', '3').replace('৪', '4').replace('৫', '5')
            .replace('৬', '6').replace('৭', '7').replace('৮', '8')
            .replace('৯', '9')
            .replace('०', '0').replace('१', '1').replace('२', '2')
            .replace('३', '3').replace('४', '4').replace('५', '5')
            .replace('६', '6').replace('७', '7').replace('८', '8')
            .replace('९', '9')
        val m = Regex("(\\d+)").find(normalized)
        if (m != null) {
            return m.groupValues[1].toIntOrNull() ?: 0
        }
        return when {
            normalized.contains("first") || normalized.contains("প্রথম") || normalized.contains("पहला") || normalized.contains("pehla") -> 1
            normalized.contains("second") || normalized.contains("দ্বিতীয়") || normalized.contains("দ্বিতীয়") || normalized.contains("दूसरा") || normalized.contains("dusra") -> 2
            normalized.contains("third") || normalized.contains("তৃতীয়") || normalized.contains("তৃতীয়") || normalized.contains("तीसरा") || normalized.contains("tisra") -> 3
            normalized.contains("fourth") || normalized.contains("চতুর্থ") || normalized.contains("चौथा") || normalized.contains("chautha") -> 4
            normalized.contains("fifth") || normalized.contains("পঞ্চম") || normalized.contains("पांचवा") || normalized.contains("panchwa") -> 5
            else -> 0
        }
    }

    private fun detectRequestedLang(low: String): String? {
        return when {
            low.contains("হিন্দি") || low.contains("hindi") || low.contains("हिंदी") -> "hi"
            low.contains("ইংলিশ") || low.contains("ইংরেজি") || low.contains("english") || low.contains("अंग्रेजी") -> "en"
            low.contains("বাংলা") || low.contains("bangla") || low.contains("बंगाली") -> "bn"
            else -> null
        }
    }

    private fun convertTextToLang(text: String, targetLang: String?, onDone: (String) -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty() || targetLang == null) {
            onDone(clean)
            return
        }
        val key = getSharedPreferences("myai", Context.MODE_PRIVATE).getString("key", "")?.trim() ?: ""
        val langName = when (targetLang) {
            "hi" -> "Hindi (Devanagari script)"
            "en" -> "English"
            else -> "Bangla (Bengali script)"
        }
        thread {
            var converted = ""
            if (key.isNotEmpty()) {
                try {
                    val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/gemini-3.5-flash-lite:generateContent")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", key)
                    conn.connectTimeout = 8000
                    conn.readTimeout = 12000
                    conn.doOutput = true
                    val prompt = "Convert or transliterate the following text into natural $langName. Fix any speech-to-text typos. Return ONLY the converted text with no quotes or explanation: $clean"
                    val body = JSONObject().put(
                        "contents",
                        JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                    )
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                    if (conn.responseCode in 200..299) {
                        val resp = conn.inputStream.bufferedReader().use { it.readText() }
                        converted = JSONObject(resp)
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")?.optJSONObject(0)
                            ?.optString("text", "")?.trim() ?: ""
                    }
                } catch (_: Exception) {}
            }
            if (converted.isEmpty()) {
                try {
                    val q = URLEncoder.encode(clean, "UTF-8")
                    val url = URL("[https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$q](https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$q)")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                    conn.connectTimeout = 6000
                    conn.readTimeout = 8000
                    if (conn.responseCode in 200..299) {
                        val resp = conn.inputStream.bufferedReader().use { it.readText() }
                        val outer = JSONArray(resp).getJSONArray(0)
                        val sb = StringBuilder()
                        for (i in 0 until outer.length()) {
                            sb.append(outer.getJSONArray(i).getString(0))
                        }
                        converted = sb.toString().trim()
                    }
                } catch (_: Exception) {}
            }
            val finalTxt = converted.ifEmpty { clean }
            handler.post { onDone(finalTxt) }
        }
    }

    private fun extractSongName(raw: String): String {
        var s = raw
        val strip = listOf(
            "ইউটিউবে", "ইউটিউব", "youtube e", "youtube", "ভ্যান্সড", "vanced", "প্লেইট", "playit",
            "গানটা", "গানটি", "গান", "ভিডিওটা", "ভিডিও", "প্লে করো", "প্লে কর", "প্লে", "চালাও", "play koro", "play",
            "गाना", "बजाओ", "चलाओ"
        )
        for (w in strip) {
            s = s.replace(Regex("(?i)$w"), " ")
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        val low = s.lowercase(Locale.ROOT)
        return when {
            low == "চলো" || low == "cholo" -> "Choo Lo"
            low.contains("আগে তুমি কভি") || low.contains("আগে তুম কভি") || low.contains("agoge tum") -> "Aaoge Tum Kabhi"
            else -> s
        }
    }

    // যেকোনো ভুল বানান, বাংলা, হিন্দি, ইংলিশ বা ভয়েস-টু-টেক্সট এরর AI দিয়ে বুঝে অ্যাকশন নেবে
    private fun resolveBgCommandWithAi(raw: String, onDone: (Boolean) -> Unit) {
        val key = getSharedPreferences("myai", Context.MODE_PRIVATE).getString("key", "")?.trim() ?: ""
        if (key.isEmpty()) {
            onDone(false)
            return
        }
        val screenCtx = ScreenReaderHelper.getScreenSummary().take(300)
        thread {
            var json: JSONObject? = null
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/gemini-3.5-flash-lite:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.connectTimeout = 9000
                conn.readTimeout = 14000
                conn.doOutput = true

                val prompt = """
You are Nabo's smart voice-command interpreter. The user speaks in Bangla, Banglish, Hindi, Hinglish, or English, and speech-to-text often has typos/mishearings (e.g., 'ডুবে যাও' = 'ইউটিউবে যাও', 'সাজবার ওপেন কর' = 'open search bar', 'আগে তুমি কভি' = 'Aaoge Tum Kabhi', 'লিখ' = 'type').
Screen context: $screenCtx
User said: "$raw"

Infer the user's TRUE intent and return ONLY a single compact JSON object (no markdown, no explanation) choosing ONE of these formats:
1. Open app: {"action":"open_app","app":"youtube|facebook|instagram|whatsapp|messenger|chrome|settings|camera|gallery|spotify|tiktok|telegram|maps"}
2. Play song/video: {"action":"play_song","app":"youtube|vanced|playit","song":"exact corrected song name"}
3. Search in app: {"action":"search_in_app","app":"youtube|google|maps|play store","query":"query converted to requested script if Hindi/Bangla/English asked"}
4. Screen control: {"action":"screen_action","type":"smart_search|open_search|submit_search|type_text|click_nth|open_chat|chat_and_type|click_send|next_reel|prev_reel|open_reels|like|comment|copy_screen|paste_text|click_call|back|home","text":"text or person name","extra":"message text for chat_and_type","index":1}
5. Send message directly: {"action":"send_social","platform":"whatsapp|instagram|messenger","target":"person or username without @","message":"message text"}
6. Incoming call: {"action":"call_action","type":"answer|reject"}
7. Sleep/stop mic: {"action":"stop_mic"}
8. Short conversational reply (if user just asked a question or chatted): {"action":"reply","text":"short 1-line reply in user's exact language"}
9. Complex multi-step autonomous task on phone (think & complete until done, skip ads, go back if needed): {"action":"autonomous_task","goal":"clear full goal"}
""".trimIndent()

                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                )
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                if (conn.responseCode in 200..299) {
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
                        json = JSONObject(text.substring(start, end + 1))
                    }
                }
            } catch (_: Exception) {}

            handler.post {
                val obj = json
                if (obj == null) {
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
                    "autonomous_task" -> {
                        val goal = obj.optString("goal", raw).trim()
                        if (goal.isNotEmpty() && !warnNeedAccessibility()) {
                            NaboAgent.start(this, goal)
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
                    "play_song" -> {
                        val app = obj.optString("app", "youtube")
                        val song = obj.optString("song", "")
                        if (song.isNotEmpty()) {
                            val note = AppHelper.playSong(this, listOf(app), song)
                            logToChat("note", note.ifEmpty { "Play: $song" })
                            enteredMedia = true
                        }
                    }
                    "search_in_app" -> {
                        val app = obj.optString("app", "youtube")
                        val q = obj.optString("query", "")
                        if (q.isNotEmpty()) {
                            val note = AppHelper.searchInApp(this, listOf(app), q)
                            logToChat("note", note.ifEmpty { "Search ($app): $q" })
                        }
                    }
                    "screen_action" -> {
                        val type = obj.optString("type", "")
                        val txt = obj.optString("text", "")
                        val extra = obj.optString("extra", "")
                        val idx = obj.optInt("index", 1)
                        if (type.isNotEmpty() && !warnNeedAccessibility()) {
                            ScreenActionHelper.arm(type, txt, idx, extra)
                            logToChat("note", "Action: $type ${txt.ifEmpty { if (idx > 1) "#$idx" else "" }}".trim())
                            enteredMedia = type in listOf("next_reel", "prev_reel", "open_reels", "click_call")
                        }
                    }
                    "send_social" -> {
                        val plat = obj.optString("platform", "whatsapp")
                        val target = obj.optString("target", "").removePrefix("@")
                        val msg = obj.optString("message", "")
                        if (target.isNotEmpty() && msg.isNotEmpty() && !warnNeedAccessibility()) {
                            val note = SocialMsgHelper.start(this, plat, target, msg)
                            if (note.isNotEmpty()) logToChat("note", note)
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

        // ১) ঘুম / বন্ধ / থামো / চুপ
        val stopWords = listOf("ঘুমাও", "বন্ধ হও", "বন্ধ করো", "থামো", "চুপ করো", "ghumao", "gumaow", "bondho", "thamo", "stop", "सो जाओ", "बंद करो", "चुप रहो")
        if (stopWords.any { low.contains(it) }) {
            NaboAgent.stop("User stopped")
            logToChat("note", "Background mic stopped")
            exitBgActiveMode(silent = false)
            return
        }

        // ২) ডিরেক্ট গান প্লে
        val wantsPlay = low.contains("প্লে") || low.contains("play") || low.contains("চালাও") || low.contains("चलाओ") || low.contains("बजाओ")
        val num = extractNumber(low)
        if (wantsPlay && num == 0 && (low.contains("গান") || low.contains("song") || low.contains("गाना") || low.contains("ইউটিউব") || low.contains("youtube") || low.contains("ভ্যান্সড") || low.contains("vanced") || low.contains("playit"))) {
            val song = extractSongName(raw)
            if (song.isNotEmpty()) {
                val appList = when {
                    low.contains("vanced") || low.contains("ভ্যান্সড") -> listOf("vanced")
                    low.contains("playit") || low.contains("প্লেইট") -> listOf("playit")
                    else -> listOf("youtube")
                }
                val note = AppHelper.playSong(this, appList, song)
                logToChat("note", note.ifEmpty { "Play: $song" })
                onDone(true)
                return
            }
        }

        // ৩) ইউটিউবে সার্চ
        if ((low.contains("ইউটিউব") || low.contains("youtube")) && (low.contains("সার্চ") || low.contains("search"))) {
            val reqLang = detectRequestedLang(low)
            val qRaw = raw.replace(
                Regex("(?i)(ইউটিউবে|ইউটিউব|youtube e|youtube|সার্চ করো|সার্চ কর|সার্চ|search koro|search|হিন্দিতে|হিন্দি তে|hindi te|বাংলায়|বাংলাতে|বাংলা তে|bangla te|ইংলিশে|ইংরেজিতে|english e)"),
                " "
            ).replace(Regex("\\s+"), " ").trim()
            if (qRaw.isNotEmpty()) {
                convertTextToLang(qRaw, reqLang) { converted ->
                    val note = AppHelper.searchInApp(this, listOf("youtube"), converted)
                    logToChat("note", note.ifEmpty { "YouTube search: $converted" })
                    onDone(false)
                }
                return
            } else {
                AppHelper.openApp(this, listOf("youtube"))
                if (!warnNeedAccessibility()) {
                    handler.postDelayed({ ScreenActionHelper.arm("open_search") }, 1200L)
                    logToChat("note", "Opened YouTube & Search bar")
                }
                onDone(false)
                return
            }
        }

        // ৪) যেকোনো নাম্বারের (১ থেকে ১০০+) ভিডিও / মেসেজ ক্লিক
        if (num > 0 && (low.contains("ভিডিও") || low.contains("video") || low.contains("वीडियो") || low.contains("মেসেজ") || low.contains("message") ||
                low.contains("নাম্বার") || low.contains("নং") || low.contains("no") || low.contains("টা") ||
                low.contains("খোলো") || low.contains("খুলো") || low.contains("প্লে") || low.contains("play"))
        ) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("click_nth", "", num)
                logToChat("note", "Opening item #$num")
                onDone(low.contains("ভিডিও") || low.contains("video") || low.contains("প্লে") || low.contains("play"))
            } else onDone(false)
            return
        }

        // ৫) সেন্ড করো
        if (low == "সেন্ড করো" || low == "সেন্ড কর" || low == "সেন্ড" || low == "পাঠাও" || low == "send koro" || low == "send" || low == "भेजो") {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("click_send")
                logToChat("note", "Clicked Send")
            }
            onDone(false)
            return
        }

        // ৬) চ্যাটে লেখা
        val chatTypeMatch = Regex("(?i)(.+?)\\s*(?:এর\\s*চ্যাটে|র\\s*চ্যাটে|er\\s*chat\\s*e)\\s*(?:বাংলায়|বাংলাতে|হিন্দিতে|ইংলিশে|ইংরেজিতে|bangla te|hindi te|english e)?\\s*(?:লেখো|লিখো|লেখ|লিখ|lekho|likho)\\s+(.+)").find(raw)
        if (chatTypeMatch != null) {
            if (!warnNeedAccessibility()) {
                val person = chatTypeMatch.groupValues[1].trim()
                val msgRaw = chatTypeMatch.groupValues[2].trim()
                val reqLang = detectRequestedLang(low)
                convertTextToLang(msgRaw, reqLang) { converted ->
                    ScreenActionHelper.arm("chat_and_type", person, 1, converted)
                    logToChat("note", "Chat ($person) type: $converted")
                    onDone(false)
                }
            } else onDone(false)
            return
        }

        // ৭) চ্যাট খোলা
        val chatOpenMatch = Regex("(?i)(.+?)\\s*(?:এর\\s*চ্যাট|র\\s*চ্যাট|er\\s*chat)\\s*(?:খোলো|খুলো|খোল|khulo|kholo|open)").find(raw)
        if (chatOpenMatch != null) {
            if (!warnNeedAccessibility()) {
                val person = chatOpenMatch.groupValues[1].trim()
                if (person.isNotEmpty()) {
                    ScreenActionHelper.arm("open_chat", person)
                    logToChat("note", "Opening chat: $person")
                }
            }
            onDone(false)
            return
        }

        // ৮) যেকোনো জায়গায় বাংলা / হিন্দি / ইংলিশে লেখা
        if (low.contains("লেখো") || low.contains("লিখো") || low.contains("লেখ") || low.contains("লিখ") ||
            low.contains("lekho") || low.contains("likho") || low.contains("likh") || low.contains("लिखो") || low.contains("type ")
        ) {
            if (!warnNeedAccessibility()) {
                val reqLang = detectRequestedLang(low)
                val toType = raw.replace(
                    Regex("(?i)(সার্চ-এ|সার্চে|search e|সার্চ বারে|সাজবারে|হিন্দিতে|হিন্দি তে|hindi te|हिंदी में|বাংলায়|বাংলাতে|বাংলা তে|bangla te|banglai|ইংলিশে|ইংরেজিতে|english e|লেখো|লিখো|লেখ|লিখ|lekho|likho|likh|लिखो|type)"),
                    " "
                ).replace(Regex("\\s+"), " ").trim()
                if (toType.isNotEmpty()) {
                    convertTextToLang(toType, reqLang) { converted ->
                        ScreenActionHelper.arm("type_text", converted)
                        logToChat("note", "Typed: $converted")
                        onDone(false)
                    }
                    return
                } else {
                    logToChat("ai", "কী লিখবো বলো?")
                    speakBg("কী লিখবো বলো?")
                }
            }
            onDone(false)
            return
        }

        // ৯) স্মার্ট সার্চ
        if (low.contains("সার্চ-এ যাও") || low.contains("সার্চে যাও") || low.contains("search e jaw") || low.contains("search e jao") ||
            low.contains("সার্চ বার") || low.contains("সাজবার") || low.contains("search bar") ||
            low.contains("সার্চ খোল") || low.contains("সার্চ খুল") || low.contains("সার্চ ওপেন") ||
            low == "সার্চ করো" || low == "সার্চ কর" || low == "search koro" || low == "search" || low.contains("सर्च")
        ) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("smart_search")
                logToChat("note", "Smart Search triggered")
            }
            onDone(false)
            return
        }

        // ১০) কপি / পেস্ট
        if (low.contains("কপি") || low.contains("copy")) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("copy_screen")
                logToChat("note", "Screen text copied")
            }
            onDone(false)
            return
        }
        if (low.contains("পেস্ট") || low.contains("paste")) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("paste_text")
                logToChat("note", "Pasted from clipboard")
            }
            onDone(false)
            return
        }

        // ১১) রিল, স্ক্রল, লাইক, কমেন্ট, ব্যাক, হোম
        if (low.contains("পরের রিল") || low.contains("নেক্সট রিল") || low.contains("porer reel") || low.contains("next reel") ||
            low.contains("নিচে স্ক্রল") || low.contains("niche scroll") || low.contains("scroll down")
        ) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("next_reel")
                logToChat("note", "Next Reel / Scroll Down")
                onDone(true)
            } else onDone(false)
            return
        }
        if (low.contains("আগের রিল") || low.contains("উপরে স্ক্রল") || low.contains("ager reel") || low.contains("scroll up")) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("prev_reel")
                logToChat("note", "Previous Reel / Scroll Up")
                onDone(true)
            } else onDone(false)
            return
        }
        if (low.contains("লাইক") || low.contains("like")) {
            if (!warnNeedAccessibility()) {
                ScreenActionHelper.arm("like")
                logToChat("note", "Liked")
                onDone(isMediaOrCallActive())
            } else onDone(false)
            return
        }
        if (low.contains("ব্যাক") || low.contains("পিছনে") || low.contains("back")) {
            if (!warnNeedAccessibility()) ScreenActionHelper.arm("back")
            onDone(false)
            return
        }
        if (low.contains("হোম") || low.contains("home")) {
            if (!warnNeedAccessibility()) ScreenActionHelper.arm("home")
            onDone(false)
            return
        }

        // ১২) কল কন্ট্রোল
        if (low.contains("কল কাট") || low.contains("কল কেটে") || low.contains("রিজেক্ট") || low.contains("reject")) {
            if (!warnNeedAccessibility()) {
                CallControlHelper.arm("reject")
                logToChat("note", "Call Rejected")
            }
            onDone(false)
            return
        }
        if (low.contains("কল ধর") || low.contains("রিসিভ") || low.contains("answer")) {
            if (!warnNeedAccessibility()) {
                CallControlHelper.arm("answer")
                logToChat("note", "Call Answered")
                onDone(true)
            } else onDone(false)
            return
        }

        // ১৩) স্ক্রিন পড়া
        if (low.contains("স্ক্রিন") || low.contains("সামনে কি") || low.contains("সামনে কী") || low.contains("screen")) {
            val s = ScreenReaderHelper.getScreenSummary()
            val reply = if (s.isNotEmpty()) s.take(220) else "স্ক্রিনে কোনো লেখা পাইনি।"
            logToChat("ai", reply)
            speakBg(reply)
            onDone(false)
            return
        }

        // ১৪) বাকি সবকিছু (ভুল বানান, হিন্দি, ইংলিশ, যেকোনো অ্যাপ খোলা বা জটিল টাস্ক) স্মার্ট AI নিজে বুঝে কাজ করবে!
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